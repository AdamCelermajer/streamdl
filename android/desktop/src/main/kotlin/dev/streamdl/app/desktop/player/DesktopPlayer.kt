package dev.streamdl.app.desktop.player

import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.desktop.FullScreen
import dev.streamdl.app.desktop.DesktopPlatform
import dev.streamdl.app.desktop.Memory
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.appScope
import dev.streamdl.app.desktop.focusScreens
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlaybackReports
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerEpisodes
import dev.streamdl.app.player.PlayerHost
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.SubtitleStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Frame
import java.awt.Window
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.Locale
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities

/** This computer around the player. (The app keeps the screen on, unless [DesktopPlatform.paused].) */
private object DesktopHost : PlayerHost {
    override fun languages(): List<String> = listOf(Locale.getDefault().language).filter { it.isNotBlank() }
    override fun fileExists(path: String) = File(path).isFile
    override fun onScreen() = true
    override fun keepScreenOn(on: Boolean) = Unit
}

/**
 * The player in the app's window, from opening to closing. The rules are the shared ones
 * ([PlayerEpisodes]); this puts mpv's picture ([VideoSurface]) over the screens of the app and the
 * controls ([ControlsWindow]) over that, and passes on keys and mouse. While the picture is all
 * there is to see, nothing of ours is drawn: the screens behind it stand still, and the window of
 * the controls is gone. Window's thread only.
 */
internal class DesktopPlayer private constructor(request: PlayRequest, private val window: ComposeWindow, val fullScreen: FullScreen) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val closed = CompletableDeferred<Unit>()
    private val platform = Platform.current as DesktopPlatform
    private val settings = platform.settings("player")
    private val surface = videoSurface()
    val mpv = Mpv(onWindow = if (surface.asksForMpvWindow) surface::onMpvWindow else null)
    val episodes = PlayerEpisodes(request, { MpvEngine(mpv, DesktopHost.languages(), scope) }, DesktopHost, scope, ::leave)
    private val wasFull = fullScreen.on
    private val controls = ControlsWindow(this, surface, window, scope)
    val session: PlaybackSession get() = episodes.session

    private val screens: Component = window.contentPane
    private val keys = KeyEventDispatcher(::onKey)
    private val sized = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
            mpv.disturbed()
            fill()
        }
    }

    /** It is minimised, covered or in front again: whether its picture can be seen decides what is counted. */
    private val covered = object : WindowAdapter() {
        override fun windowActivated(e: WindowEvent) = stir()
        override fun windowDeactivated(e: WindowEvent) = stir()
        override fun windowStateChanged(e: WindowEvent) = stir()
    }

    init {
        VideoQuality.weakGraphics = isWeakGraphics(window)
        mpv.setVolume(settings.getString(VOLUME)?.toIntOrNull() ?: 100)
        window.layeredPane.add(surface.component, JLayeredPane.PALETTE_LAYER as Any)
        window.layeredPane.addComponentListener(sized)
        window.addWindowListener(covered)
        window.addWindowStateListener(covered)
        fill()
        surface.whenReady { handle -> if (handle == VideoSurface.NONE) mpv.cannotDraw() else mpv.drawInto(handle, surface.mpvOptions) }
        surface.beforeItGoes {
            mpv.close()
            runBlocking { withTimeoutOrNull(1000) { mpv.gone() } }
        }
        // Their state stays, and they are there again at once; but nothing in them moves or is drawn.
        screens.isVisible = false
        appScope.launch { Memory.forgetPictures() }
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keys)
        episodes.nextUp.start(request)
        scope.launch { snapshotFlow { episodes.session }.collectLatest(::play) }
        scope.launch {
            while (isActive) {
                rest()
                episodes.tick()
                controls.tick()
                val ui = session.ui
                platform.paused.value = !(ui.playing || ui.waiting) || ui.error != null || ui.over || session.live.sound
                // (Another program in front can lie over it, or not: nobody says which.)
                mpv.setInSight(window.isActive && window.extendedState and Frame.ICONIFIED == 0)
            }
        }
        // What mpv tells of (it pauses, it waits, it is over) does not wait for the next look.
        scope.launch { mpv.state.collect { stir() } }
    }

    private var resting: CompletableJob? = null

    /** The time until the next look at how it goes: short while something moves that is seen or waited for. */
    private suspend fun rest() {
        val ui = session.ui
        val live = session.live
        // (What it is that plays is found out in the first looks, and they are counted.)
        val moves = controls.isUsed() || ui.waiting || ui.buffering || live.reconnecting || !live.decided || episodes.nextUp.state.value.card != null
        mpv.often = moves
        if (moves) return delay(TICK_MS)
        val job = Job()
        resting = job
        withTimeoutOrNull(if (ui.playing) QUIET_TICK_MS else PAUSED_TICK_MS) { job.join() }
        resting = null
    }

    /** Something happened: a long [rest] is over. */
    fun stir() {
        resting?.complete()
    }

    private suspend fun play(session: PlaybackSession) = coroutineScope {
        launch { session.followTorrent(controls::isShown) }
        session.load(null)
        Times.mark("video asked for")
        session.attachSubtitles()
    }

    private fun fill() {
        val pane = window.layeredPane
        surface.component.setBounds(0, 0, pane.width, pane.height)
    }

    // ---- What keys and mouse do -----------------------------------------------------------------

    fun retry() {
        scope.launch { session.retry() }
    }

    fun setStyle(style: SubtitleStyle) {
        scope.launch { session.setSubtitleStyle(style) }
    }

    fun close() = session.close()

    fun setVolume(percent: Int) {
        mpv.setMuted(false)
        mpv.setVolume(percent)
    }

    private fun volumeBy(percent: Int) = setVolume(mpv.state.value.volume + percent)
    fun toggleMuted() = mpv.setMuted(!mpv.state.value.muted)

    private var wheel = 0.0

    /** [notches]: down is above 0. */
    fun onWheel(notches: Double) {
        wheel -= notches * 5
        val whole = wheel.toInt()
        wheel -= whole
        if (whole != 0) volumeBy(whole)
    }

    private var click: Job? = null

    /** On the picture itself. One pauses, two make it full screen. */
    fun onClick() {
        if (click?.isActive == true) {
            click?.cancel()
            fullScreen.toggle()
        } else {
            click = scope.launch {
                delay(DOUBLE_CLICK_MS)
                if (canPlay) session.togglePlay()
            }
        }
    }

    private val canPlay get() = session.started && !session.failed && !session.ended

    /** Keys that are held down repeat themselves; those that switch something count once. */
    private var held = 0

    /** Every key pressed in the app's window is the player's, whatever has the focus there. */
    private fun onKey(e: KeyEvent): Boolean {
        val from = SwingUtilities.getWindowAncestor(e.component) ?: e.component
        if (from !== window && !controls.isWindow(from)) return false
        // (The window's own: Alt+F4, Cmd+Q. On a Mac Cmd+F or Ctrl+Cmd+F is the full screen.)
        if (e.isAltDown || e.isControlDown || e.isMetaDown) return false
        if (e.id == KeyEvent.KEY_RELEASED) held = 0
        val taken = if (e.id == KeyEvent.KEY_PRESSED) press(e.keyCode, again = held == e.keyCode).also { held = e.keyCode } else isOurs(e.keyCode)
        if (!taken) controls.pass(e)
        return true
    }

    /** In a menu some keys move about in it, and the others are its own. */
    private fun isOurs(key: Int) = key in if (controls.menu != null) MENU_KEYS else KEYS

    private fun press(key: Int, again: Boolean): Boolean {
        controls.touched()
        if (!isOurs(key)) return false
        if (controls.menu != null && key != KeyEvent.VK_ESCAPE) controls.step(key != KeyEvent.VK_UP) else when (key) {
            KeyEvent.VK_LEFT, KeyEvent.VK_J -> if (canPlay) session.seekBy(-STEP_MS)
            KeyEvent.VK_RIGHT, KeyEvent.VK_L -> if (canPlay) session.seekBy(STEP_MS)
            KeyEvent.VK_UP -> volumeBy(5)
            KeyEvent.VK_DOWN -> volumeBy(-5)
            else -> if (!again) once(key)
        }
        return true
    }

    private fun once(key: Int) {
        when (key) {
            KeyEvent.VK_ESCAPE -> if (controls.menu != null) controls.menu = null else if (fullScreen.on) fullScreen.leave() else close()
            KeyEvent.VK_F, KeyEvent.VK_F11 -> fullScreen.toggle()
            KeyEvent.VK_SPACE, KeyEvent.VK_K -> if (canPlay) session.togglePlay()
            KeyEvent.VK_M -> toggleMuted()
            KeyEvent.VK_N -> if (episodes.nextUp.state.value.next != null) episodes.nextUp.next()
            KeyEvent.VK_C -> if (canPlay) controls.menu = PlayerMenu.SUBTITLES
        }
    }

    // ---- The end -----------------------------------------------------------------------------

    /** The session is over: the app is there again. What mpv draws into has to outlive it. */
    private fun leave() {
        if (!closed.complete(Unit)) return
        scope.cancel()
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys)
        platform.paused.value = false
        settings.putString(VOLUME, mpv.state.value.volume.toString())
        if (!wasFull) fullScreen.leave()
        screens.isVisible = true
        controls.close()
        surface.close()
        mpv.close()
        window.layeredPane.removeComponentListener(sized)
        window.removeWindowListener(covered)
        window.removeWindowStateListener(covered)
        surface.component.isVisible = false
        window.focusScreens()
        ending = CoroutineScope(Dispatchers.Main).launch {
            mpv.gone()
            window.layeredPane.remove(surface.component)
        }
    }

    companion object {
        private const val TICK_MS = 250L

        /** While it plays with nothing over the picture: for the intro, the next episode and the saved place. */
        private const val QUIET_TICK_MS = 1_000L
        private const val PAUSED_TICK_MS = 5_000L
        private const val STEP_MS = 10_000L
        private const val DOUBLE_CLICK_MS = 250L
        private const val VOLUME = "volume"
        private val MENU_KEYS = setOf(KeyEvent.VK_ESCAPE, KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_TAB)
        private val KEYS = setOf(
            KeyEvent.VK_ESCAPE, KeyEvent.VK_F, KeyEvent.VK_F11, KeyEvent.VK_SPACE, KeyEvent.VK_K, KeyEvent.VK_M, KeyEvent.VK_N, KeyEvent.VK_C,
            KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_J, KeyEvent.VK_L,
        )

        /** mpv of the player before is still being stopped. */
        private var ending: Job? = null

        /** Plays [request] in [window]; returns when the player was closed: by the user, or because [until] returned. */
        suspend fun play(request: PlayRequest, window: ComposeWindow, fullScreen: FullScreen, until: suspend () -> Unit) = coroutineScope {
            val player = DesktopPlayer(request, window, fullScreen)
            try {
                val other = launch {
                    until()
                    player.close()
                }
                player.closed.await()
                other.cancel()
            } finally {
                // (Cancelled: the window is going away.)
                player.close()
                player.leave()
            }
        }

        /** Before the app ends: the account knows the last place in the video. */
        suspend fun finish() {
            PlaybackReports.sent()
            ending?.join()
        }
    }
}
