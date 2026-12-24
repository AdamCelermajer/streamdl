package dev.streamdl.app.listen

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.live.ListenState
import dev.streamdl.app.live.Listening
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Android side of [Listening]: what the app's screens see of the sound that [ListenService]
 * plays, and what they ask of it. The service lives only while there is something to hear (or
 * paused); after [stop], an end or an error it is gone. Main thread only.
 */
internal object Listen : Listening {
    private const val TAG = "StreamDL"
    private const val EXTRA_OPEN = "dev.streamdl.app.extra.OPEN_LISTENING"

    private val now = MutableStateFlow<ListenState?>(null)
    private val screen = MutableStateFlow(false)
    private val scope = MainScope()
    private var app: Application? = null
    private var freshLink: Job? = null

    /** The one that plays, if any. */
    internal var service: ListenService? = null

    /** What the next service that starts is to play. */
    private var pending: PlayRequest? = null

    override val state: StateFlow<ListenState?> = now.asStateFlow()
    override val screenRequest: StateFlow<Boolean> = screen.asStateFlow()

    /** [app]: the process's application. */
    fun of(app: Application): Listening {
        this.app = app
        return this
    }

    override fun screenShown() {
        screen.value = false
    }

    override fun play(request: PlayRequest) {
        val current = now.value
        screen.value = true
        if (current != null && current.error == null && current.request.url == request.url && current.request.videoId == request.videoId) {
            // Tapped again: it is on already.
            resume()
            return
        }
        // One thing at a time: a video in its small window ends.
        PlayerActivity.closeCurrent()
        open(request)
    }

    private fun open(request: PlayRequest) {
        freshLink?.cancel()
        now.value = ListenState(request)
        pending = request
        val running = service
        if (running != null) running.takePending() else start()
    }

    private fun start() {
        val app = app ?: return
        try {
            app.startService(Intent(app, ListenService::class.java).setAction(ListenService.ACTION_PLAY))
        } catch (e: IllegalStateException) {
            // The app was left in this very moment.
            Log.w(TAG, "listening: the service could not start (${e.javaClass.simpleName})")
            pending = null
            now.value = null
        }
    }

    override fun pause() {
        service?.pause()
    }

    override fun resume() {
        service?.resume()
    }

    override fun seekTo(positionMs: Long) {
        service?.seekTo(positionMs)
    }

    override fun setSpeed(speed: Float) {
        service?.setSpeed(speed)
    }

    /** The link may have expired meanwhile: a fresh one is asked for, as in the video player. */
    override fun retry() {
        val failed = now.value ?: return
        if (failed.error == null) return
        val request = failed.request
        val stream = request.stream
        if (stream == null) {
            open(request)
            return
        }
        now.value = ListenState(request)
        freshLink?.cancel()
        freshLink = scope.launch {
            val fresh = try {
                withContext(Dispatchers.IO) { CoreProvider.get().run { resolveStream(freshStream(stream)) } }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "listening: no fresh link (${t.javaClass.simpleName})")
                now.value = failed
                return@launch
            }
            open(request.copy(url = fresh.url, headers = fresh.headers))
        }
    }

    override fun stop() {
        freshLink?.cancel()
        pending = null
        screen.value = false
        now.value = null
        service?.end()
    }

    // -- for the service

    /** What is to be played, once. */
    internal fun take(): PlayRequest? = pending.also { pending = null }

    internal fun show(change: (ListenState) -> ListenState) {
        now.value = now.value?.let(change)
    }

    /** It cannot be played (any more): the app says so, and the service ends. */
    internal fun fail(text: String) {
        show { it.copy(playing = false, loading = false, reconnecting = false, error = HomeNetwork.explained(text, it.request.url)) }
        service?.end()
    }

    /** The system or the user (who swiped the app away) ended [gone]. */
    internal fun onServiceGone(gone: ListenService) {
        if (service === gone) {
            service = null
            if (pending == null && now.value?.error == null && freshLink?.isActive != true) now.value = null
        }
        // Something new was chosen while an older service was on its way out and took the start with it.
        if (pending != null && service == null) start()
    }

    // -- the notification

    /** Opens the app with what is being listened to: as `DownloadNotifications.openDownloads`. */
    internal fun openIntent(context: Context): Intent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN, true)
        }

    /** `MainActivity`: every intent it is started with. */
    fun onActivityIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN, false) != true) return
        intent.removeExtra(EXTRA_OPEN) // once: not again when the activity is recreated
        if (now.value != null) screen.value = true
    }
}
