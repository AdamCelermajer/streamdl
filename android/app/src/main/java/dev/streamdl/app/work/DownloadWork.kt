package dev.streamdl.app.work

import android.Manifest
import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.data.Connectivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** background downloading. */
object DownloadWork {
    private const val TAG = "StreamDL"
    internal const val JOB_ID = 4201

    /** The job for a queue in which everything waits for Wi-Fi. */
    private const val WIFI_JOB_ID = 4205
    private const val PERMISSION_REQUEST_CODE = 4202

    /** Small private settings of the background work. */
    private const val PREFS = "streamdl.work"

    /** String set: the ids of the downloads [pauseForSystemStop] paused, to be resumed without the user. */
    private const val KEY_SYSTEM_PAUSED = "system_paused"

    /**
     * Boolean extra on the main activity's intent when a download notification was tapped:
     * show the Downloads tab. `MainActivity` hands its intents to [onActivityIntent].
     */
    const val EXTRA_OPEN_DOWNLOADS = "dev.streamdl.app.extra.OPEN_DOWNLOADS"

    /**
     * Extra next to [EXTRA_OPEN_DOWNLOADS]: the Resume button of the "Paused" notification was
     * tapped (Android 14+, where it opens the app): resume every paused download. Its value is
     * [resumeToken]: any app can start the main activity, but only this one knows it.
     */
    internal const val EXTRA_RESUME_DOWNLOADS = "dev.streamdl.app.extra.RESUME_DOWNLOADS"

    /** True while the job or the service is alive in this process. */
    internal val running = AtomicBoolean(false)
    private val askedForNotifications = AtomicBoolean(false)

    private val openDownloads = MutableStateFlow(false)

    /**
     * True from a tap on a download notification until the ui has switched to the Downloads tab
     * and said so with [downloadsShown].
     */
    val openDownloadsRequest: StateFlow<Boolean> = openDownloads.asStateFlow()

    /** `MainActivity`: every intent it is started with (`onCreate` of a new activity, `onNewIntent`). */
    fun onActivityIntent(intent: Intent?) {
        val token = intent?.getStringExtra(EXTRA_RESUME_DOWNLOADS)
        if (intent != null && token != null && AppStartup.appContext?.let { resumeToken(it) } == token) {
            intent.removeExtra(EXTRA_RESUME_DOWNLOADS) // once: not again when the activity is recreated
            // Reopened from the recent apps list, the task brings its first intent again: that
            // is no tap on Resume.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) resumeAllFromNotification()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false) != true) return
        intent.removeExtra(EXTRA_OPEN_DOWNLOADS) // a recreated activity must not jump there again
        openDownloads.value = true
    }

    /** A random text, kept: the notification can be older than this process. */
    @Synchronized
    internal fun resumeToken(context: Context): String {
        val prefs = context.getSharedPreferences("work", Context.MODE_PRIVATE)
        return prefs.getString("resume_token", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("resume_token", it).apply() }
    }

    /** The Resume button of the "Paused" notification, with the app in front (see [EXTRA_RESUME_DOWNLOADS]). */
    private fun resumeAllFromNotification() {
        val app = AppStartup.appContext ?: return
        AppStartup.appScope.launch(Dispatchers.IO) {
            try {
                val core = CoreProvider.get()
                core.resumeAllDownloads()
                // The job shows them from here on; the app is in front and on its Downloads tab.
                DownloadNotifications.cancelStatus(app)
            } catch (t: Throwable) {
                Log.w(TAG, "downloads: could not resume (${t.javaClass.simpleName})")
            }
            ensureRunning(app)
        }
    }

    /** The ui has shown the Downloads tab for [openDownloadsRequest]. */
    fun downloadsShown() {
        openDownloads.value = false
    }

    /**
     * Makes sure background downloading is running while the core has active downloads:
     * a user-initiated data transfer job on Android 14+, a foreground service before.
     * Safe to call any number of times, from any thread. Also asks for the notification
     * permission (Android 13+) the first time there is something to show.
     */
    fun ensureRunning(context: Context) {
        val app = context.applicationContext
        val activity = context.findActivity()
        AppStartup.appScope.launch(Dispatchers.IO) {
            var remaining = DownloadMonitor.UNKNOWN_BYTES
            var waitsForWifi = false
            val active = try {
                val core = CoreProvider.get()
                // The app is in front again: what the system had made it pause goes on.
                if (AppStartup.isAppVisible) resumeSystemPaused(app, core)
                core.hasActiveDownloads().also { active ->
                    if (active) {
                        val items = core.downloads()
                        remaining = DownloadMonitor.remainingBytes(items)
                        waitsForWifi = DownloadNotifications.waitsForWifi(items)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "downloads: the core is not available (${t.javaClass.simpleName})")
                false
            }
            if (!active) return@launch
            withContext(Dispatchers.Main) {
                requestNotificationPermission(activity ?: AppStartup.resumedActivity)
                start(app, remaining, waitsForWifi)
            }
        }
    }

    /**
     * The job or the service has just ended because nothing was active. A download that was
     * added in that very moment found `running` still set and started nothing: look once more.
     */
    internal fun recheckSoon(context: Context) {
        val app = context.applicationContext
        AppStartup.appScope.launch {
            delay(1_500) // the system has taken note of the finished job by then
            ensureRunning(app)
        }
    }

    /**
     * The system (or the user, through it) has stopped the background work: pause every
     * download in the Rust core too. Waits a moment for it, because the process can be killed
     * right after and the pause must be on disk by then; never longer than [waitMs], so a busy
     * core cannot hold up the main thread.
     */
    internal fun pauseAllNow(context: Context, waitMs: Long = 1_500) {
        val app = context.applicationContext
        val done = CountDownLatch(1)
        Thread({
            try {
                val core = CoreProvider.get()
                core.stopMovingLibrary()
                core.pauseAllDownloads()
            } catch (t: Throwable) {
                Log.w(TAG, "downloads: could not pause (${t.javaClass.simpleName})")
            } finally {
                done.countDown()
            }
        }, "streamdl-pause").start()
        runCatching { done.await(waitMs, TimeUnit.MILLISECONDS) }
    }

    /**
     * The system has stopped the background work for a reason of its own (a time limit, a quota,
     * the state of the device): pauses what is queued, preparing or running in the Rust core and
     * notes which downloads these were. Unlike a pause by the user they go on by themselves, see
     * [resumeSystemPaused]. Waits like [pauseAllNow].
     */
    internal fun pauseForSystemStop(context: Context, waitMs: Long = 1_500) {
        val app = context.applicationContext
        val done = CountDownLatch(1)
        Thread({
            try {
                val core = CoreProvider.get()
                // (The videos left are offered on the Downloads page.)
                core.stopMovingLibrary()
                val ids = core.downloads().filter(DownloadNotifications::isActive).map { it.id }
                if (ids.isNotEmpty()) {
                    // Noted first, and on disk before the pause: the process can be killed right after.
                    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    synchronized(systemPausedLock) {
                        val all = prefs.getStringSet(KEY_SYSTEM_PAUSED, emptySet()).orEmpty() + ids
                        prefs.edit().putStringSet(KEY_SYSTEM_PAUSED, all).commit()
                    }
                    ids.forEach { id -> runCatching { core.pauseDownload(id) } }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "downloads: could not pause (${t.javaClass.simpleName})")
            } finally {
                done.countDown()
            }
        }, "streamdl-pause").start()
        runCatching { done.await(waitMs, TimeUnit.MILLISECONDS) }
    }

    private val systemPausedLock = Any()

    /**
     * Resumes the downloads [pauseForSystemStop] paused, if they are still paused (the user can
     * have cancelled them since). Called when the background work runs again and when the app
     * comes to the front. Reads a small file and talks to the core: not for the main thread.
     */
    internal fun resumeSystemPaused(context: Context, core: StreamCore) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = synchronized(systemPausedLock) {
            val noted = prefs.getStringSet(KEY_SYSTEM_PAUSED, emptySet()).orEmpty().toSet()
            if (noted.isNotEmpty()) prefs.edit().remove(KEY_SYSTEM_PAUSED).commit()
            noted
        }
        if (ids.isEmpty()) return
        try {
            core.downloads()
                .filter { it.state == DownloadState.PAUSED && it.id in ids }
                .forEach { item -> runCatching { core.resumeDownload(item.id) } }
        } catch (t: Throwable) {
            Log.w(TAG, "downloads: could not resume (${t.javaClass.simpleName})")
        }
    }

    /**
     * The job or the service has ended and none is running: shows what is left of the queue as
     * a notification that can stay ("Paused" with Resume, or what the queue waits for).
     */
    internal fun workEnded(context: Context) {
        val app = context.applicationContext
        AppStartup.appScope.launch(Dispatchers.IO) {
            try {
                val items = CoreProvider.get().downloads()
                if (!running.get()) DownloadNotifications.showStatus(app, items)
            } catch (t: Throwable) {
                Log.w(TAG, "downloads: the core is not available (${t.javaClass.simpleName})")
            }
        }
    }

    /** `AppStartup`: the queue changed (every `DownloadsChanged`). Keeps the status notification right. */
    internal fun onQueueChanged(context: Context, items: List<DownloadItem>) {
        DownloadNotifications.refreshStatus(context.applicationContext, items, running.get())
        // Mobile data was allowed, or something else was added: no longer a job for the Wi-Fi alone.
        val waits = DownloadNotifications.waitsForWifi(items)
        if (waitedForWifi && !waits && items.any(DownloadNotifications::isActive)) ensureRunning(context)
        waitedForWifi = waits
    }

    @Volatile
    private var waitedForWifi = false

    /** `remainingBytes`: what is still to download, or [DownloadMonitor.UNKNOWN_BYTES]. */
    private fun start(app: Context, remainingBytes: Long, waitsForWifi: Boolean) {
        if (running.get()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // No foreground service as a fallback here: when the job cannot be scheduled (the app is
            // not visible), a data-sync service may not be started either. AppStartup calls
            // ensureRunning again as soon as an activity is shown; until then downloads run as
            // long as the process lives.
            if (waitsForWifi) scheduleForWifi(app) else scheduleJob(app, remainingBytes)
            return
        }
        startService(app)
    }

    /** True if the job is scheduled (or already was). */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleJob(app: Context, remainingBytes: Long): Boolean {
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return false
        // schedule() with the id of a running job would stop that job: leave it alone.
        if (scheduler.getPendingJob(JOB_ID) != null) return true
        // The one that waited for Wi-Fi has it: the system is about to start it.
        val wifi = Connectivity.state(app).let { it.online && !it.metered }
        if (wifi && scheduler.getPendingJob(WIFI_JOB_ID)?.isUserInitiated == true) return true
        val scheduled = schedule(scheduler) {
            JobInfo.Builder(JOB_ID, ComponentName(app, DownloadJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                // The first estimate; the job corrects it as sizes become known and bytes arrive.
                .setEstimatedNetworkBytes(
                    if (remainingBytes > 0) remainingBytes else JobInfo.NETWORK_BYTES_UNKNOWN.toLong(),
                    0L,
                )
        }
        if (scheduled) scheduler.cancel(WIFI_JOB_ID)
        return scheduled
    }

    /**
     * Everything that is active waits for Wi-Fi: no job runs until there is some, so the phone can
     * sleep. Android 14+. [endedJob]: the job that has just found that out.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    internal fun scheduleForWifi(app: Context, endedJob: Int = 0) {
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (endedJob != WIFI_JOB_ID && scheduler.getPendingJob(WIFI_JOB_ID) != null) return
        fun job() = JobInfo.Builder(WIFI_JOB_ID, ComponentName(app, DownloadJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
        // (The system called it Wi-Fi and the app did not: not again and again.)
        if (endedJob != WIFI_JOB_ID && schedule(scheduler) { job().setUserInitiated(true) }) return
        // A user-initiated job is not always accepted from the background. The usual kind gets a few
        // minutes at a time, and goes on until the downloads are done.
        schedule(scheduler) { if (endedJob == WIFI_JOB_ID) job().setMinimumLatency(15 * 60_000L) else job() }
    }

    private fun schedule(scheduler: JobScheduler, job: () -> JobInfo.Builder): Boolean = try {
        val scheduled = scheduler.schedule(job().build()) == JobScheduler.RESULT_SUCCESS
        if (!scheduled) Log.w(TAG, "downloads: the transfer job was not accepted")
        scheduled
    } catch (t: Throwable) {
        // Not allowed while the app is not visible, or the permission is missing.
        Log.w(TAG, "downloads: could not schedule the transfer job (${t.javaClass.simpleName})")
        false
    }

    private fun startService(app: Context) {
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        } catch (t: Throwable) {
            // Not allowed from the background (Android 12+): AppStartup calls ensureRunning again
            // when the app is opened; until then downloads run as long as the process lives.
            Log.w(TAG, "downloads: could not start the foreground service (${t.javaClass.simpleName})")
        }
    }

    private fun requestNotificationPermission(activity: Activity?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || activity == null) return
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!askedForNotifications.compareAndSet(false, true)) return
        runCatching { activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST_CODE) }
    }

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
