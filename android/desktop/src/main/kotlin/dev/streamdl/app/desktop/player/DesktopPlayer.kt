package dev.streamdl.app.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.desktop.FullScreen
import dev.streamdl.app.desktop.DesktopPlatform
import dev.streamdl.app.desktop.Memory
import dev.streamdl.app.desktop.SmallWindow
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.appScope
import dev.streamdl.app.desktop.comeForward
import dev.streamdl.app.desktop.focusScreens
import dev.streamdl.app.desktop.player.linux.Caution
import dev.streamdl.app.desktop.player.linux.HdrScreen
import dev.streamdl.app.desktop.player.linux.HdrWindow
import com.sun.jna.Native
import dev.streamdl.app.desktop.linux.DBus
import dev.streamdl.app.desktop.linux.MediaControls
import dev.streamdl.app.desktop.linux.MediaKeys
import dev.streamdl.app.desktop.linux.NowShown
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlaybackReports
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerEpisodes
import dev.streamdl.app.player.PlayerHost
import dev.streamdl.app.player.SubtitleStyle
import dev.streamdl.app.player.isWebLink
import dev.streamdl.app.player.sanitizeHeaders
import dev.streamdl.app.torrents.isTorrentAddress
import dev.streamdl.app.ui.desk.DeskKeys
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Component
import java.awt.Frame
import java.awt.Window
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowStateListener
import java.io.File
import java.util.Locale
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities

/** This computer around the player. (The app keeps the screen on, unless [DesktopPlatform.paused].) */
private object DesktopHost : PlayerHost {
    override fun languages(): List<String> = listOf(Locale.getDefault().language).filter { it.isNotBlank() }
    override fun downloadLanguages() = dev.streamdl.app.player.downloadLanguages()
    override fun fileExists(path: String) = File(path).isFile
    override fun onScreen() = true
    override fun keepScreenOn(on: Boolean) = Unit
    override fun warm(request: PlayRequest) {
        if (isWebLink(request.url) && !isTorrentAddress(request.url) && !Kinds.hasLogo(request.kind)) FilmBytes.warm(request.url, sanitizeHeaders(request.headers), FilmBytes.NEXT_MS)
    }
    override fun cool() = FilmBytes.forget()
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
    private val caution = Caution.current
    private val surface = videoSurface()
    val mpv = Mpv(onWindow = if (surface.asksForMpvWindow) surface::onMpvWindow else null)
    val episodes = PlayerEpisodes(request, { MpvEngine(mpv, DesktopHost.languages(), scope) }, DesktopHost, scope, ::leave)
    private val wasFull = fullScreen.on

    init {
        // First what takes time without this thread: mpv makes its window while the controls are being made.
        VideoQuality.weakGraphics = isWeakGraphics(window)
        surface.whenReady { handle -> if (handle == VideoSurface.NONE) mpv.cannotDraw() else mpv.drawInto(handle, surface.mpvOptions) }
        fill()
        window.layeredPane.add(surface.component, JLayeredPane.PALETTE_LAYER as Any)
    }

    val small = SmallWindow(window, fullScreen, platform.settings("window"))
    private val controls = ControlsWindow(this, surface, window, scope)
    private val hdr = if (Os.current == Os.LINUX && HdrWindow.isPossible) HdrWindow(mpv, controls::touched, ::press, ::close, ::noHdr).also { it.content = { controls.Content() } } else null

    /** mpv was told what to play, or that takes longer. */
    private val asked = CompletableDeferred<Unit>()
    val session: PlaybackSession get() = episodes.session

    private val screens: Component = window.contentPane
    private val keys = KeyEventDispatcher(::onKey)
    private val sized = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
            mpv.disturbed()
            fill()
        }
    }
    private val isMinimized get() = window.extendedState and Frame.ICONIFIED != 0
    private val minimized = WindowStateListener { mpv.setHidden(isMinimized) }

    init {
        mpv.setVolume(settings.getString(VOLUME)?.toIntOrNull() ?: 100)
        setFill(session.prefs.fillScreen)
        window.layeredPane.addComponentListener(sized)
        // (A window of mpv's own would get another size without a picture.)
        if (!surface.asksForMpvWindow) window.addWindowStateListener(minimized)
        surface.beforeItGoes {
            mpv.close()
            runBlocking { withTimeoutOrNull(1000) { mpv.gone() } }
        }
        // Their state stays, and they are there again at once; but nothing in them moves or is drawn.
        DeskKeys.elsewhere = true
        screens.isVisible = false
        // (That stops all of Java for a moment: not before the first picture.)
        scope.launch {
            mpv.state.first { it.started || it.failed || it.missing != null }
            withContext(Dispatchers.Default) { Memory.forgetPictures() }
        }
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keys)
        episodes.nextUp.start(request)
        hdr?.let { scope.launch { useIt(it) } }
        scope.launch { snapshotFlow { episodes.session }.collectLatest(::play) }
        // At every change, and as often as somebody can see it; a picture alone needs next to nothing.
        scope.launch {
            // (To draw the controls for the first time takes this thread longer than to tell mpv what to play.)
            withTimeoutOrNull(ASKED_MS) { asked.await() }
            merge(mpv.state, snapshotFlow { controls.isShown() }).collectLatest {
                while (true) {
                    tick()
                    val alone = !controls.isShown() && session.live.decided && !session.ui.waiting && episodes.nextUp.state.value.card == null
                    delay(if (alone) ALONE_MS else TICK_MS)
                }
            }
        }
    }

    private fun tick() {
        episodes.tick()
        controls.tick()
        val ui = session.ui
        media?.let(::tell)
        platform.paused.value = !(ui.playing || ui.waiting) || ui.error != null || ui.over || session.live.sound
        // (Another program in front can lie over it, or not: nobody says which.)
        mpv.setInSight(hdr?.isOpen == true || (window.isActive || small.on) && !isMinimized)
        small.shapeIs(mpv.state.value.shape)
        episodes.nextUp.small = small.on
    }

    /** An HDR film in full screen moves to the window that can show it, as long as the screen is in HDR mode. */
    private suspend fun useIt(hdr: HdrWindow) {
        val films = mpv.state.map { it.started && it.hdr }.distinctUntilChanged()
        combine(films, snapshotFlow { fullScreen.on && hdrWorks }) { film, full -> film && full }.distinctUntilChanged().collectLatest { wanted ->
            val screen = if (!wanted) null else withContext(Dispatchers.IO) { HdrScreen.of(HdrScreen.all(), HdrWindow.screens(), HdrWindow.screenOf(window)) }?.takeIf { it.hdr }
            if (screen != null) caution?.begins(Caution.Doing.HDR)
            if (screen != null) hdr.open(screen.name)
            else if (hdr.isOpen) {
                hdr.leave(Native.getComponentID(surface.component), surface.mpvOptions)
                caution?.wentWell()
            }
            controls.drawn = hdr.takeIf { it.isOpen }
            if (screen == null) return@collectLatest
            if (withTimeoutOrNull(COMES_MS) { while (mpv.drawsWith() != HdrWindow.CONTEXT) delay(100) } == null) noHdr()
            delay(SURE_MS)
            caution?.wentWell()
        }
    }

    /** The window for HDR did not come, or its controls could not be drawn: the film goes on in the app's. */
    private fun noHdr() {
        caution?.withoutHdr()
        hdrWorks = false
    }

    private var hdrWorks by mutableStateOf(caution?.hdr == true)

    /** The media keys of the desktop. (Windows and macOS have none here yet.) */
    private val media = if (Os.current != Os.LINUX) null else MediaControls(object : MediaKeys {
        private fun run(work: () -> Unit) = SwingUtilities.invokeLater { if (!closed.isCompleted) work() }
        override fun play() = run { if (canPlay && !session.ui.playing) session.togglePlay() }
        override fun pause() = run { if (canPlay && session.ui.playing) session.togglePlay() }
        override fun next() = run { if (episodes.nextUp.state.value.next != null) episodes.nextUp.next() }
        override fun seekBy(ms: Long) = run { if (canPlay && session.ui.durationMs > 0) session.seekBy(ms) }
        override fun stop() = run { this@DesktopPlayer.close() }
        override fun raise() = run { window.comeForward() }
    }, DBus::session)

    private fun tell(media: MediaControls) {
        val ui = session.ui
        val request = session.request
        media.show(NowShown(request.title, request.subtitle.orEmpty(), ui.playing, ui.durationMs, ui.durationMs > 0, episodes.nextUp.state.value.next != null), ui.positionMs)
    }

    private suspend fun play(session: PlaybackSession) = coroutineScope {
        if (caution != null) {
            caution.begins(Caution.Doing.FILM)
            val before = mpv.state.value.video
            launch {
                mpv.state.first { it.missing != null || it.video != before && (it.started || it.failed) }
                delay(SURE_MS)
                caution.wentWell()
            }
        }
        launch { session.followTorrent(controls::isShown) }
        session.load(null)
        Times.mark("video asked for")
        asked.complete(Unit)
        session.attachSubtitles()
    }

    private fun fill() {
        val pane = window.layeredPane
        surface.component.setBounds(0, 0, pane.width, pane.height)
        val scale = window.graphicsConfiguration.defaultTransform.scaleX
        mpv.setSize((pane.width * scale).toInt(), (pane.height * scale).toInt())
    }

    // ---- What keys and mouse do -----------------------------------------------------------------

    fun retry() {
        scope.launch { session.retry() }
    }

    fun setStyle(style: SubtitleStyle) {
        scope.launch { session.setSubtitleStyle(style) }
    }

    /** The picture on all of the screen, or whole. */
    fun setFill(fill: Boolean) {
        session.prefs.fillScreen = fill
        mpv.setAll(mapOf("panscan" to if (fill) "1" else "0"))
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

    /** On the picture itself. One pauses, two make it full screen. The small window has a button to pause, and two make it large. */
    fun onClick() {
        if (small.on && small.moved) return
        if (click?.isActive == true) {
            click?.cancel()
            if (small.on) small.leave() else fullScreen.toggle()
        } else {
            click = scope.launch {
                delay(DOUBLE_CLICK_MS)
                if (canPlay && !small.on) session.togglePlay()
            }
        }
    }

    private fun toggleFull() {
        if (small.on) small.leave()
        else fullScreen.toggle()
    }

    /** The small window, and back. (A sound has nothing to show there.) */
    fun toggleSmall() {
        if (!SmallWindow.isPossible || session.live.sound && !small.on) return
        controls.open(null)
        small.toggle()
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

    /** In an open menu the arrows move about, and the others do what they always do. */
    private fun isOurs(key: Int) = key in KEYS && (controls.open == null || key !in ARROWS)

    /** A key that did not come through a window of Java. */
    fun press(key: Int) {
        press(key, again = false)
    }

    private fun press(key: Int, again: Boolean): Boolean {
        controls.touched()
        if (!isOurs(key)) return false
        when (key) {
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
            KeyEvent.VK_ESCAPE -> if (controls.open != null) controls.open(null) else if (small.on) small.leave() else if (fullScreen.on) fullScreen.leave() else close()
            KeyEvent.VK_F, KeyEvent.VK_F11 -> toggleFull()
            KeyEvent.VK_P -> toggleSmall()
            KeyEvent.VK_SPACE, KeyEvent.VK_K -> if (canPlay) session.togglePlay()
            KeyEvent.VK_M -> toggleMuted()
            KeyEvent.VK_N -> if (episodes.nextUp.state.value.next != null) episodes.nextUp.next()
            KeyEvent.VK_C -> if (canPlay) controls.key(BarMenu.Subtitles)
            KeyEvent.VK_A -> if (canPlay) controls.key(BarMenu.Sound)
            KeyEvent.VK_S -> if (canPlay) controls.key(BarMenu.Settings)
        }
    }

    // ---- The end -----------------------------------------------------------------------------

    /** The session is over: the app is there again. What mpv draws into has to outlive it. */
    private fun leave() {
        if (!closed.complete(Unit)) return
        scope.cancel()
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys)
        platform.paused.value = false
        FilmBytes.forget()
        settings.putString(VOLUME, mpv.state.value.volume.toString())
        val aside = small.on && !window.isActive
        small.leave(full = false)
        if (!wasFull) fullScreen.leave()
        // (Another program is being used: the app's window does not come up over that.)
        if (aside) window.toBack()
        screens.isVisible = true
        media?.close()
        controls.close()
        hdr?.close()
        surface.close()
        mpv.close()
        window.layeredPane.removeComponentListener(sized)
        window.removeWindowStateListener(minimized)
        surface.component.isVisible = false
        window.focusScreens()
        DeskKeys.elsewhere = false
        ending = CoroutineScope(Dispatchers.Main).launch {
            mpv.gone()
            caution?.wentWell()
            window.layeredPane.remove(surface.component)
        }
    }

    companion object {
        private const val TICK_MS = 250L
        private const val ALONE_MS = 1000L
        private const val ASKED_MS = 60L

        /** The window for HDR is there by then, and a driver that falls over has done it by then. */
        private const val COMES_MS = 4000L
        private const val SURE_MS = 3000L
        private const val STEP_MS = 10_000L
        private const val DOUBLE_CLICK_MS = 250L
        private const val VOLUME = "volume"
        private val ARROWS = setOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN)
        private val KEYS = setOf(
            KeyEvent.VK_ESCAPE, KeyEvent.VK_F, KeyEvent.VK_F11, KeyEvent.VK_SPACE, KeyEvent.VK_K, KeyEvent.VK_M, KeyEvent.VK_N, KeyEvent.VK_C,
            KeyEvent.VK_A, KeyEvent.VK_S, KeyEvent.VK_J, KeyEvent.VK_L, KeyEvent.VK_P,
        ) + ARROWS

        /** mpv of the player before is still being stopped. */
        private var ending: Job? = null

        /** Plays [request] in [window]; returns when the player was closed: by the user, or because [until] returned. */
        suspend fun play(request: PlayRequest, window: ComposeWindow, fullScreen: FullScreen, until: suspend () -> Unit) = coroutineScope {
            if (isWebLink(request.url)) FilmBytes.ask(request.url, sanitizeHeaders(request.headers))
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
