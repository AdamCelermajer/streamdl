package dev.streamdl.app.data

import dev.streamdl.app.platform.connectForPictures
import dev.streamdl.app.ui.common.loadFirstPictures
import dev.streamdl.app.ui.theme.Palette
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import coil3.SingletonImageLoader
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.AndroidPlatform
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.pictureLoader
import dev.streamdl.app.work.DownloadNotifications
import dev.streamdl.app.work.DownloadWork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Process start-up wiring of the [platform] code, called once from `StreamDlApp.onCreate`:
 * notification channel, the core's folders and keys (through [CoreProvider]), connectivity ->
 * `setOnline`, and restarting the download queue's background work.
 */
object AppStartup {
    private const val TAG = "StreamDL"

    /** Lives as long as the process: work that must outlive a screen (progress reports, start-up). */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var resumed: WeakReference<Activity>? = null

    @Volatile
    private var startedCount = 0

    /** The application, once [init] ran. */
    @Volatile
    internal var appContext: Application? = null
        private set

    /** The activity the user is looking at, if any (for runtime permission requests). */
    val resumedActivity: Activity? get() = resumed?.get()

    /** True while one of the app's activities is visible. */
    val isAppVisible: Boolean get() = startedCount > 0

    private var firstPictures = false

    /** Home begins with the rows of the last time: their pictures come along, and the servers of the next ones are connected to. */
    private suspend fun firstPictures(app: Application) {
        firstPictures = true
        if (Platform.current.isTv || !Connectivity.isOnline(app)) return
        val rows = runCatching { CoreProvider.await().savedHome() }.getOrNull().orEmpty().map { it.row }
        val screen = app.resources.displayMetrics
        loadFirstPictures(app, rows, screen.widthPixels, screen.density)
        connectForPictures(rows.take(3).mapNotNull { it.items.firstOrNull()?.poster })
    }

    fun init(app: Application) {
        appContext = app
        // The shared UI's platform, and the core: created on first use with
        // the data key of its own files and the connectivity it starts with.
        val platform = AndroidPlatform(app)
        Platform.current = platform
        // Before anything is drawn.
        if (platform.isTv) Palette.onTelevision()
        SingletonImageLoader.setSafe(::pictureLoader)
        CoreProvider.factory = platform::createCore
        DownloadNotifications.createChannels(app)

        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedCount++
                // Background work cannot always be started from the background: catch up now.
                if (startedCount == 1) {
                    DownloadWork.ensureRunning(activity)
                    appScope.launch(Dispatchers.IO) { if (firstPictures) connectForPictures() else firstPictures(app) }
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedCount = (startedCount - 1).coerceAtLeast(0)
            }

            override fun onActivityResumed(activity: Activity) {
                resumed = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumed?.get() === activity) resumed = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        appScope.launch(Dispatchers.IO) {
            try {
                // Creates the Rust bridge with filesDir / cacheDir / <external files>/Downloads; the
                // persisted download queue is re-added in there.
                val core = CoreProvider.get()
                core.setOnline(Connectivity.isOnline(app))
                // The notification of a paused or waiting queue follows the queue, also with no job running.
                launch {
                    core.events.collect { event ->
                        // (Caught: a failure here must not end the connectivity watch below.)
                        if (event is CoreEvent.DownloadsChanged) runCatching { DownloadWork.onQueueChanged(app, event.items) }
                    }
                }
                DownloadWork.ensureRunning(app)
                var online: Boolean? = null
                Connectivity.observeState(app).collect { network ->
                    // First: a download that must not use mobile data does not start on it.
                    runCatching { core.setMetered(network.metered) }
                    if (network.online == online) return@collect
                    online = network.online
                    runCatching { core.setOnline(network.online) }
                    if (network.online) DownloadWork.ensureRunning(app)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "start-up failed: ${t.javaClass.simpleName}")
            }
        }
    }
}
