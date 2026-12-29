package dev.streamdl.app.work

import android.app.Notification
import android.content.Context
import android.util.Log
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the progress notification up to date while the core has active downloads, posts the
 * "finished" notification of each download that completes, and tells its owner (the job or the
 * service) when there is nothing left to do.
 *
 * Creating the core here also restarts a persisted queue after the process was killed, and
 * downloads the system had stopped go on (see [DownloadWork.goOn]).
 */
internal class DownloadMonitor(
    context: Context,
    /** Called on the main thread when the queue changed, at most about once a second. */
    private val onUpdate: (Update) -> Unit,
    /**
     * Called once on the main thread when no download is queued, preparing or running, with the
     * final count of the bytes downloaded since this monitor started.
     */
    private val onIdle: (transferredBytes: Long) -> Unit,
    /**
     * Called on the main thread: true when all that is active has waited for Wi-Fi for a while
     * (there is nothing to do, and the phone may sleep), false when that is over.
     */
    private val onWaitsForWifi: (waits: Boolean) -> Unit,
) {
    /** The state of the queue, as the owner shows and reports it. */
    class Update(
        /** The ongoing progress notification. */
        val notification: Notification,
        /** Bytes downloaded since this monitor started. Never goes down. */
        val transferredBytes: Long,
        /** [transferredBytes] plus what is still to download, or [UNKNOWN_BYTES]. */
        val estimatedBytes: Long,
    )

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Everything below is only touched on the main thread.

    /** The queue as last heard of, from an event or from a re-read. */
    private var latest: List<DownloadItem>? = null

    /** Counts the events: a re-read that an event overtook is thrown away. */
    private var eventCount = 0L

    /** Every download in the queue, as last seen. */
    private val known = HashMap<String, DownloadItem>()
    /** Left the queue, finished or cancelled not known yet: the item and how often it was checked. */
    private val leaving = HashMap<String, Pair<DownloadItem, Int>>()
    private var transferred = 0L

    private var waitTicks = 0

    /** [tick]: a second has passed. */
    private fun lookWhetherItWaits(items: List<DownloadItem>, tick: Boolean) {
        val waits = DownloadNotifications.waitsForWifi(items)
        val before = waitTicks >= WIFI_TICKS
        waitTicks = if (!waits) 0 else if (tick) (waitTicks + 1).coerceAtMost(WIFI_TICKS) else waitTicks
        val now = waitTicks >= WIFI_TICKS
        if (now != before) onWaitsForWifi(now)
    }

    fun start() {
        scope.launch {
            val core = try {
                withContext(Dispatchers.IO) {
                    CoreProvider.get().also { DownloadWork.goOn(app, it) }
                }
            } catch (t: Throwable) {
                Log.e("StreamDL", "downloads: the core did not start (${t.javaClass.simpleName})")
                onIdle(0L)
                return@launch
            }
            launch {
                core.events.collect { event ->
                    if (event is CoreEvent.DownloadsChanged) {
                        latest = event.items
                        eventCount++
                        lookWhetherItWaits(event.items, tick = false)
                    }
                }
            }
            var idleTicks = 0
            var shown: List<DownloadItem>? = null
            var shownMoving = false
            var shownOthers = false
            var tick = 0
            val watch = DownloadDiary.Watch(app)
            while (isActive) {
                watch.look()
                // Events can be dropped (no replay): re-read the queue every few seconds.
                val reread = latest == null || tick % 5 == 0
                val eventsBefore = eventCount
                val (active, fresh) = withContext(Dispatchers.IO) {
                    core.hasActiveDownloads() to if (reread) core.downloads() else null
                }
                // An event that came in while the queue was read is the newer of the two.
                if (fresh != null && eventCount == eventsBefore) latest = fresh
                val items = latest ?: fresh.orEmpty()
                tick++
                track(core, items)
                // What only other profiles have goes on too. (Read only where it makes a difference.)
                val idle = active && items.none(DownloadNotifications::isActive)
                val all = if (idle || DownloadNotifications.waitsForWifi(items)) withContext(Dispatchers.IO) { core.allDownloads() } else items
                val others = idle && all.any(DownloadNotifications::isActive)
                // Active without a download: finished videos go to another folder.
                val moving = idle && !others
                if ((items != shown || moving != shownMoving || others != shownOthers) && (active || items.any { it.state == DownloadState.PAUSED })) {
                    // Also when everything has just been paused: the notification says so at once.
                    shown = items
                    shownMoving = moving
                    shownOthers = others
                    val notification = DownloadNotifications.build(app, items, moving = moving, others = others)
                    onUpdate(Update(notification, transferred, if (others) UNKNOWN_BYTES else estimate(items)))
                }
                lookWhetherItWaits(all, tick = true)
                if (active) {
                    idleTicks = 0
                } else if (++idleTicks >= 2) {
                    // Two checks in a row: one item finishing right before the next starts is not "idle".
                    // The queue above can be a few seconds old: look once more, so that the download
                    // that finished last gets its notification too (and its last bytes are counted).
                    track(core, withContext(Dispatchers.IO) { core.downloads() })
                    onIdle(transferred)
                    return@launch
                }
                delay(1000)
            }
        }
    }

    fun stop() {
        scope.cancel()
    }

    /** Counts the bytes that arrived since the last look and notices downloads that left the queue. */
    private suspend fun track(core: StreamCore, items: List<DownloadItem>) {
        val ids = HashSet<String>(items.size)
        for (item in items) {
            ids += item.id
            leaving.remove(item.id)
            val before = known.put(item.id, item) ?: continue // first sight: nothing to count yet
            // Only what came over the network while it was downloading. The step from 0 to the
            // size of the partial file, when a download is taken up again, is no transfer.
            if (before.state != DownloadState.DOWNLOADING) continue
            val delta = item.downloadedBytes - before.downloadedBytes
            if (delta > 0) transferred += delta // (a restarted download counts from where it is again)
        }
        for (id in known.keys.filter { it !in ids }) {
            known.remove(id)?.let { leaving[id] = it to 0 }
        }
        if (leaving.isEmpty()) return

        // Finished = it has a Completed badge under the same id. A cancelled download has none.
        val waiting = leaving.values.map { it.first }
        val finished = withContext(Dispatchers.IO) {
            waiting.filter { item ->
                runCatching {
                    core.downloadBadges(item.metaId).any { it.downloadId == item.id && it.state == DownloadState.COMPLETED }
                }.getOrDefault(false)
            }
        }
        for (item in finished) {
            leaving.remove(item.id)
            // What arrived between the last look and the end, if it was downloading at that look.
            if (item.state == DownloadState.DOWNLOADING) {
                item.totalBytes?.let { total -> if (total > item.downloadedBytes) transferred += total - item.downloadedBytes }
            }
            DownloadNotifications.notifyFinished(app, item)
        }
        // The badge of a download that has just finished can come a moment later: look a few times.
        for ((item, checks) in leaving.values.toList()) {
            if (checks + 1 >= LEAVING_CHECKS) leaving.remove(item.id) else leaving[item.id] = item to checks + 1
        }
    }

    private fun estimate(items: List<DownloadItem>): Long {
        val remaining = remainingBytes(items)
        return if (remaining == UNKNOWN_BYTES) UNKNOWN_BYTES else transferred + remaining
    }

    companion object {
        const val UNKNOWN_BYTES = -1L
        private const val LEAVING_CHECKS = 4

        /** The Wi-Fi can be back in a moment: seconds before the work counts as waiting. */
        private const val WIFI_TICKS = 10

        /**
         * What the queued, preparing and running downloads still have to fetch, or [UNKNOWN_BYTES]
         * if the size of one of them is not known yet.
         */
        fun remainingBytes(items: List<DownloadItem>): Long {
            var sum = 0L
            for (item in items) {
                if (!DownloadNotifications.isActive(item)) continue
                val total = item.totalBytes?.takeIf { it > 0 } ?: return UNKNOWN_BYTES
                sum += (total - item.downloadedBytes).coerceAtLeast(0)
            }
            return sum
        }
    }
}
