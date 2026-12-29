@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.streamdl.app.platform

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.Transfer
import dev.streamdl.app.bridge.TransferAction
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateCompleted
import platform.Foundation.NSUserDefaults
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.setValue
import platform.Foundation.writeToFile
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Downloads in a background URLSession (docs/IOS_DESIGN.md 4.2). Rust resolves each download and
 * sends `TransferReady` with the final URL; this moves the bytes, also while the app is
 * suspended or after iOS ended it, and reports back to Rust (`transferProgress`,
 * `transferFinished`, `transferFailed`).
 *
 * - All state is touched on [queue] (one operation at a time), also the session's callbacks.
 * - A task's `taskDescription` is its download id. Where its file goes (`staging_path`) is kept
 *   in the user defaults, so that a task that finishes after a relaunch still finds its place.
 * - Pause cancels the task with resume data (kept as a file by id); a later `TransferReady` for
 *   the id continues from it.
 */
internal class Transfers(
    /** False while the core runs without its storage key: then the queue lacks the downloads whose stream is sealed. */
    private val cleanUpAllowed: () -> Boolean,
) : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private val queue = NSOperationQueue().apply {
        maxConcurrentOperationCount = 1
        name = "streamdl.transfers"
    }
    private val defaults = NSUserDefaults.standardUserDefaults
    private val tasks = HashMap<String, NSURLSessionDownloadTask>()
    /** Ids whose task was cancelled on purpose (pause, cancel): its "cancelled" error is not a failure. */
    private val stopping = HashSet<String>()
    /** Ids whose paused task still hands over its resume data, each with the number of that pause. */
    private val pausing = HashMap<String, Int>()
    private var pauses = 0
    /** What is begun as soon as that data is there: sooner it would start from zero. */
    private val next = HashMap<String, Transfer>()
    private val lastReport = HashMap<String, Long>()
    private var backgroundEventsDone: (() -> Unit)? = null
    /**
     * When the session last said its events were all delivered while no handler was waiting (a
     * relaunch: the session is made at start, before the app delegate hands over its handler).
     * A handler that comes within a few seconds is called at once; an older mark is stale.
     */
    private var eventsFinishedAt: Long? = null
    private var tasksLoaded = false
    private val waiting = ArrayList<() -> Unit>()

    val session: NSURLSession = run {
        val id = (NSBundle.mainBundle.bundleIdentifier ?: "io.github.adamcelermajer.streamdl") + ".transfers"
        val config = NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(id)
        config.sessionSendsLaunchEvents = true
        config.discretionary = false
        config.HTTPMaximumConnectionsPerHost = 4
        NSURLSession.sessionWithConfiguration(config, delegate = this, delegateQueue = queue)
    }

    private val core: StreamCore get() = CoreProvider.get()

    /** Starts following the core's transfer events (once the core exists). */
    fun start(scope: CoroutineScope) {
        session.getAllTasksWithCompletionHandler { all ->
            queue.addOperationWithBlock {
                all?.forEach { t ->
                    val task = t as? NSURLSessionDownloadTask ?: return@forEach
                    val id = task.taskDescription ?: return@forEach
                    if (task.state != NSURLSessionTaskStateCompleted) tasks[id] = task
                }
                tasksLoaded = true
                waiting.forEach { it() }
                waiting.clear()
            }
        }
        scope.launch(Dispatchers.Default) {
            val core = CoreProvider.await()
            // (Listens before the transfers are read below: none that is handed over in between is missed.)
            launch(start = CoroutineStart.UNDISPATCHED) {
                core.events.collect { event ->
                    when (event) {
                        is CoreEvent.TransferReady -> onQueue { begin(event.transfer) }
                        is CoreEvent.TransferControl -> onQueue { control(event.downloadId, event.action) }
                        else -> {}
                    }
                }
            }
            // Transfers that were handed over before this collector started.
            core.activeTransfers().forEach { t -> onQueue { begin(t) } }
            // Tasks of downloads that are gone (cancelled while the app was not running). Not in a
            // run without the storage key: the downloads whose stream is sealed are missing from
            // the queue then, but they are not gone (Android leaves them alone too).
            if (!cleanUpAllowed()) return@launch
            val known = core.allDownloads().map { it.id }.toSet()
            onQueue {
                tasks.keys.filter { it !in known }.forEach { id ->
                    stopping += id
                    tasks.remove(id)?.cancel()
                    forget(id)
                }
            }
        }
    }

    /** iOS relaunched the app for this session's events: [done] is called once they are handled. */
    fun handleBackgroundEvents(done: () -> Unit) {
        queue.addOperationWithBlock {
            val finished = eventsFinishedAt
            eventsFinishedAt = null
            if (finished != null && monotonicMillis() - finished < 10_000L) {
                // They were delivered just before the handler came: done now.
                dispatch_async(dispatch_get_main_queue()) { done() }
            } else {
                backgroundEventsDone = done
            }
        }
    }

    private fun onQueue(block: () -> Unit) {
        queue.addOperationWithBlock {
            if (tasksLoaded) block() else waiting += block
        }
    }

    private fun begin(t: Transfer) {
        setStaging(t.downloadId, t.stagingPath)
        if (t.downloadId in pausing) {
            next[t.downloadId] = t
            return
        }
        val running = tasks[t.downloadId]
        if (running != null && running.state != NSURLSessionTaskStateCompleted) return // it goes on
        val resume = resumeData(t.downloadId)
        val task = if (resume != null) {
            session.downloadTaskWithResumeData(resume)
        } else {
            val url = NSURL.URLWithString(t.url) ?: run {
                core.transferFailed(t.downloadId, null, "The download link is not valid")
                return
            }
            val request = NSMutableURLRequest.requestWithURL(url)
            t.headers.forEach { (k, v) -> request.setValue(v, forHTTPHeaderField = k) }
            session.downloadTaskWithRequest(request)
        }
        dropResumeData(t.downloadId)
        task.taskDescription = t.downloadId
        tasks[t.downloadId] = task
        stopping -= t.downloadId
        rank()
        task.resume()
        // For the "download finished" message.
        dispatch_async(dispatch_get_main_queue()) { Notifications.ask() }
    }

    /**
     * The system chooses which of its tasks run, also while the app is suspended: those that come
     * first in the queue are asked for first. (It may do otherwise.)
     */
    private fun rank() {
        core.allDownloads().filter { it.id in tasks }.forEachIndexed { place, item -> tasks[item.id]?.priority = if (place == 0) 1f else (0.5f - 0.1f * place).coerceAtLeast(0.1f) }
    }

    private fun control(id: String, action: TransferAction) {
        val task = tasks.remove(id)
        stopping += id
        next.remove(id)
        when (action) {
            TransferAction.PAUSE -> if (task != null) {
                val pause = ++pauses
                pausing[id] = pause
                task.cancelByProducingResumeData { data ->
                    queue.addOperationWithBlock {
                        // (Not after a cancel: it would belong to another file.)
                        if (pausing[id] == pause) {
                            pausing.remove(id)
                            if (data != null) saveResumeData(id, data)
                            next.remove(id)?.let(::begin)
                        }
                    }
                }
            }
            TransferAction.CANCEL -> {
                pausing.remove(id)
                task?.cancel()
                forget(id)
            }
        }
    }

    /** Another task has taken its place (the download was cancelled and begun anew): what it reports is of no use. */
    private fun isOld(id: String, task: NSURLSessionTask): Boolean = tasks[id].let { it != null && it.taskIdentifier != task.taskIdentifier }

    // ---- URLSession delegate (on [queue]) ------------------------------------------------------

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        val id = downloadTask.taskDescription ?: return
        if (isOld(id, downloadTask)) return
        val now = monotonicMillis()
        if (now - (lastReport[id] ?: 0L) < 1000L) return
        lastReport[id] = now
        runCatching { core.transferProgress(id, totalBytesWritten, totalBytesExpectedToWrite.takeIf { it > 0 }) }
    }

    override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didFinishDownloadingToURL: NSURL) {
        val id = downloadTask.taskDescription ?: return
        if (isOld(id, downloadTask)) return
        tasks.remove(id)
        val status = (downloadTask.response as? NSHTTPURLResponse)?.statusCode?.toInt()
        if (status != null && status >= 400) {
            stopping += id // didCompleteWithError has no error for this: reported here
            runCatching { core.transferFailed(id, status, "The server answered $status") }
            return
        }
        val staging = staging(id) ?: return
        // (It was being paused, and is complete after all.)
        pausing.remove(id)
        next.remove(id)
        // The temporary file is deleted when this returns: moved now.
        val files = NSFileManager.defaultManager
        files.removeItemAtPath(staging, null)
        val moved = files.moveItemAtURL(didFinishDownloadingToURL, toURL = NSURL.fileURLWithPath(staging), error = null)
        stopping += id
        if (!moved) {
            runCatching { core.transferFailed(id, null, "The finished file could not be moved into place") }
            return
        }
        // (Null: only another profile has it, and nobody is told of it here.)
        val name = runCatching { core.downloads().firstOrNull { it.id == id }?.title }.getOrNull()
        val finished = runCatching { core.transferFinished(id, staging) }.isSuccess
        forget(id)
        if (finished && name != null) Notifications.finished(id, name)
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        val id = task.taskDescription ?: return
        // An older task of a download that already runs again (started anew after a relaunch):
        // its resume data would belong to an older link.
        if (isOld(id, task)) return
        tasks.remove(id)
        val error = didCompleteWithError ?: return // finished: handled in didFinishDownloadingTo
        if (stopping.remove(id)) return // paused or cancelled on purpose
        // Kept for every failure, also a cancellation by iOS: when the app is swiped away, iOS
        // cancels its background tasks and hands over resume data at the next start. Rust is told
        // as for a network error; it tries again, and the new task goes on from the resume data.
        (error.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData)?.let { saveResumeData(id, it) }
        val status = (task.response as? NSHTTPURLResponse)?.statusCode?.toInt()?.takeIf { it >= 400 }
        runCatching { core.transferFailed(id, status, error.localizedDescription) }
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        val done = backgroundEventsDone ?: run {
            eventsFinishedAt = monotonicMillis()
            return
        }
        backgroundEventsDone = null
        dispatch_async(dispatch_get_main_queue()) { done() }
    }

    // ---- what is kept between launches ----------------------------------------------------------

    private fun stagingMap(): Map<String, String> =
        (defaults.dictionaryForKey(STAGING_KEY) ?: emptyMap<Any?, Any?>()).entries
            .mapNotNull { (k, v) -> (k as? String)?.let { key -> (v as? String)?.let { key to it } } }.toMap()

    // Kept relative to the downloads folder (StagingPaths): the app's container moves when the
    // app is updated or signed again, and a task can finish after that.
    private fun staging(id: String): String? = stagingMap()[id]?.let { StagingPaths.fromStored(IosFolders.downloads, it) }

    private fun setStaging(id: String, path: String) {
        defaults.setObject(stagingMap() + (id to StagingPaths.toStored(IosFolders.downloads, path)), forKey = STAGING_KEY)
    }

    private fun forget(id: String) {
        defaults.setObject(stagingMap() - id, forKey = STAGING_KEY)
        dropResumeData(id)
        lastReport.remove(id)
    }

    private fun resumePath(id: String): String =
        IosFolders.resumeDataDir + "/" + id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "x" }

    private fun resumeData(id: String): NSData? = NSData.dataWithContentsOfFile(resumePath(id))

    private fun saveResumeData(id: String, data: NSData) {
        data.writeToFile(resumePath(id), atomically = true)
    }

    private fun dropResumeData(id: String) {
        NSFileManager.defaultManager.removeItemAtPath(resumePath(id), null)
    }
}

private const val STAGING_KEY = "transfers.staging"

/** The app's scope for work that outlives a screen (transfers, connectivity). */
internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
