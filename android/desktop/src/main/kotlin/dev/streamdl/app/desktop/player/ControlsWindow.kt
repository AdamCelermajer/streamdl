package dev.streamdl.app.desktop.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.desktop.AtTheDesk
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.desktop.comeForward
import dev.streamdl.app.desktop.takesKeys
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.ui.theme.StreamDlTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyBoundsAdapter
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.roundToInt

/** Another way to show the controls than a window ([ControlsWindow.drawn]). */
internal interface DrawnControls {
    fun controlsShown(shown: Boolean)
}

/**
 * The controls, in a transparent window that lies exactly over the picture (nothing of Compose can
 * be drawn over that itself). It is there only while it has something to show: any window over the
 * picture makes the system put the two together for every frame. While it is gone, the mouse is
 * watched on the picture. It never takes the focus: the keys go to the app's window.
 */
internal class ControlsWindow(private val player: DesktopPlayer, private val surface: VideoSurface, private val owner: ComposeWindow, private val scope: CoroutineScope) {
    /** The bars are shown. */
    var shown by mutableStateOf(true)
        private set

    /** The menu that is open above its button. */
    var open by mutableStateOf<BarMenu?>(null)
        private set

    /** It was opened with a key. */
    var openedByKey = false
        private set

    fun open(menu: BarMenu?, byKey: Boolean = false) {
        openedByKey = byKey
        open = menu
        touched()
    }

    /** The key of [menu]: opens it, and closes it again. Nothing where the bar has no button for it. */
    fun key(menu: BarMenu) {
        if (open == menu) open(null) else if (menu.isThere(player.session, player.mpv.state.value, player.episodes.nextUp.state.value.next != null)) open(menu, byKey = true)
    }

    /** Something in them is being dragged. */
    var held = false
        set(value) {
            field = value
            touched()
        }

    /** The mouse is on them. */
    var under = false
        set(value) {
            if (field == value) return
            field = value
            touched()
        }

    /** How much later than the picture the subtitles come. It is of one video: the next one begins without. */
    var subtitleDelayMs by mutableStateOf(0)
        private set
    private var delayOf: PlaybackSession? = null

    fun delaySubtitles(ms: Int) {
        delayOf = player.session
        subtitleDelayMs = ms.coerceIn(-MOST_DELAY_MS, MOST_DELAY_MS)
        player.mpv.setAll(mapOf("sub-delay" to (subtitleDelayMs / 1000.0).toString()))
    }

    /** How much later than the picture the sound comes. It is of one video, too. */
    var soundDelayMs by mutableStateOf(0)
        private set

    fun delaySound(ms: Int) {
        delayOf = player.session
        soundDelayMs = ms
        player.mpv.setAll(mapOf("audio-delay" to (ms / 1000.0).toString()))
    }

    /** How far up the subtitles were moved, in percent of the picture. */
    var subtitleHeight by mutableStateOf(player.session.prefs.subtitleHeight)
        private set

    fun moveSubtitles(percent: Int) {
        subtitleHeight = percent.coerceIn(0, MOST_HEIGHT)
        player.session.prefs.subtitleHeight = subtitleHeight
        placeSubtitles()
    }

    private val picture = surface.component
    private val dialog = ComposeDialog(owner, Dialog.ModalityType.MODELESS)
    private var touchedAt = monotonicMillis()
    private var closed = false

    private val placed = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) = follow()
        override fun componentMoved(e: ComponentEvent) = follow()
        override fun componentShown(e: ComponentEvent) = follow()
    }
    private val moved = object : HierarchyBoundsAdapter() {
        override fun ancestorMoved(e: HierarchyEvent) = follow()
        override fun ancestorResized(e: HierarchyEvent) = follow()
    }
    /** A Mac moves them with the small window by itself, and what is drawn in them has its place from the size before. */
    private val ownPlace = object : ComponentAdapter() {
        override fun componentMoved(e: ComponentEvent) = if (player.small.on) follow() else Unit
        override fun componentResized(e: ComponentEvent) {
            if (!player.small.on) return
            follow()
            layAgain(dialog)
            dialog.validate()
        }

        private fun layAgain(component: Component) {
            component.invalidate()
            (component as? Container)?.components?.forEach(::layAgain)
        }
    }
    private val mouse = object : MouseAdapter() {
        override fun mouseMoved(e: MouseEvent) = at(e.locationOnScreen)
        override fun mouseDragged(e: MouseEvent) {
            at(e.locationOnScreen)
            if (player.small.on) player.small.dragged(e)
        }

        override fun mouseReleased(e: MouseEvent) {
            if (!player.small.on) return
            player.small.released()
            if (e.component === picture && e.button == MouseEvent.BUTTON1) player.onClick()
        }

        override fun mousePressed(e: MouseEvent) {
            touched()
            // (The other program stays the one that is used.)
            if (player.small.on) return player.small.pressed(e)
            owner.comeForward()
            // (The one that goes back.)
            if (e.button == 4) return player.close()
            // (Over the controls the picture is what none of them has taken.)
            if (e.component === picture && e.button == MouseEvent.BUTTON1) player.onClick()
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            touched()
            if (e.component === picture) player.onWheel(e.preciseWheelRotation)
        }
    }

    init {
        dialog.isUndecorated = true
        dialog.isTransparent = true
        dialog.focusableWindowState = false
        // (Else the desktops on Linux keep it out from under their own bar, also over a full screen. It is above everything then, so it goes with the app.)
        if (Os.current == Os.LINUX) dialog.type = Window.Type.POPUP
        dialog.setContent { Content() }
        surface.controls(dialog, owner)
        picture.addComponentListener(placed)
        picture.addHierarchyBoundsListener(moved)
        if (surface.placesControls) dialog.addComponentListener(ownPlace)
        for (one in listOf(picture, dialog)) {
            one.addMouseListener(mouse)
            one.addMouseMotionListener(mouse)
            one.addMouseWheelListener(mouse)
        }
    }

    @Composable
    fun Content() = AtTheDesk(window = null, keys = false) { StreamDlTheme { PlayerControls(player, this) } }

    fun isShown() = shown
    fun isWindow(component: Component) = component === dialog

    /** A key or the mouse: they come up, and stay for a while. */
    fun touched() {
        if (closed || !isAllowed) return
        touchedAt = monotonicMillis()
        player.episodes.nextUp.touched()
        shown = true
        there(true)
    }

    private var last: Point? = null

    /** Windows that come and go under a mouse that rests make it "move", too. */
    private fun at(place: Point) {
        val before = last
        last = place
        if (before != null && abs(before.x - place.x) + abs(before.y - place.y) >= 2) touched()
    }

    /** A few times a second. */
    fun tick() {
        val session = player.session
        val ui = session.ui
        val rests = ui.playing && !ui.waiting && ui.error == null && !session.live.sound
        // (A sound has no picture they could be in the way of.)
        if (session.live.sound) shown = true
        if (shown && rests && open == null && !held && !under && monotonicMillis() - touchedAt > SHOWN_MS) shown = false
        if (delayOf != null && delayOf !== session) {
            delaySubtitles(0)
            delaySound(0)
            delayOf = null
        }
        val silent = player.mpv.state.value.silent
        if (silent && !this.silent) touched()
        this.silent = silent
        player.mpv.watched = shown
        placeSubtitles()
        val text = session to player.small.on
        if (session.started && text != textOf) {
            if (textOf?.second == true || text.second) player.mpv.setAll(mapOf("sub-font-size" to if (text.second) TEXT_SIZE_SMALL else TEXT_SIZE))
            textOf = text
        }
        // What shows without the bars.
        val other = !rests || ui.buffering || player.episodes.nextUp.state.value.card != null || player.episodes.skipIntro.run { offered && fresh }
        there((shown || other) && isAllowed)
        // (Pulled at fast, the small window can leave them behind by the last step on Windows.)
        if (Os.current == Os.WINDOWS && player.small.on) follow()
    }

    private var silent = false

    private var subtitlePlace = 100

    /** The video whose subtitles have their size, and whether that is the one for the small window. */
    private var textOf: Pair<PlaybackSession, Boolean>? = null

    /** They make room for the bar. */
    private fun placeSubtitles() {
        val room = if (shown && !player.small.on) (100f * SUBTITLE_ROOM / height).roundToInt().coerceAtMost(40) else 0
        val place = 100 - maxOf(room, subtitleHeight)
        if (place == subtitlePlace) return
        subtitlePlace = place
        player.mpv.setAll(mapOf("sub-pos" to place.toString()))
    }

    /** Of the window, in the measure of what is drawn in it. */
    var height = 1000

    private var isThere = false

    /** (On Linux their window would lie over the other programs, too.) */
    private val isAllowed get() = Os.current != Os.LINUX || drawn != null || owner.isActive

    private fun there(wanted: Boolean) {
        if (wanted == isThere || closed) return
        isThere = wanted
        drawn?.let {
            scope.launch {
                if (!wanted) delay(FADE_MS)
                if (isThere == wanted && drawn === it) it.controlsShown(wanted)
            }
            return
        }
        if (wanted) return follow()
        picture.cursor = NONE
        last = MouseInfo.getPointerInfo()?.location
        scope.launch {
            delay(FADE_MS)
            if (isThere) return@launch
            dialog.isVisible = false
            surface.controlsShown(false)
        }
    }

    /** They are in the picture itself, and not in a window over it. */
    var drawn: DrawnControls? = null
        set(value) {
            if (field === value) return
            field?.controlsShown(false)
            field = value
            if (value == null) return follow()
            dialog.isVisible = false
            surface.controlsShown(false)
            value.controlsShown(isThere)
        }

    private fun follow() {
        if (closed || drawn != null || !isThere || !picture.isShowing || picture.width <= 0) return
        val place = Rectangle(picture.locationOnScreen, picture.size)
        if (dialog.bounds != place && !(surface.placesControls && dialog.isVisible && !player.small.on)) dialog.bounds = place
        if (dialog.isVisible) return
        leaveFullScreenAlone(dialog)
        dialog.isVisible = true
        picture.cursor = null
        surface.controlsShown(true)
    }

    /** Compose tells every window that is shown to be no full screen, and on X11 that ends the one of the app's window. */
    private fun leaveFullScreenAlone(component: Component) {
        component.componentListeners.filter { it.javaClass.simpleName == "FullscreenAdapter" }.forEach(component::removeComponentListener)
        (component as? Container)?.components?.forEach(::leaveFullScreenAlone)
    }

    /** A key that is not the player's own is for what has the focus in here. */
    fun pass(e: KeyEvent) {
        val to = target ?: dialog.takesKeys()?.also { target = it } ?: return
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(to, KeyEvent(to, e.id, e.`when`, e.modifiersEx, e.keyCode, e.keyChar, e.keyLocation))
    }

    private var target: Component? = null

    fun close() {
        if (closed) return
        closed = true
        picture.removeComponentListener(placed)
        picture.removeHierarchyBoundsListener(moved)
        dialog.dispose()
    }

    companion object {
        /** Subtitles further up than this would leave the picture. */
        const val MOST_HEIGHT = 80

        private const val SHOWN_MS = 2500L

        /** What the bar takes of the [height], with the time over the mouse. */
        private const val SUBTITLE_ROOM = 110
        private const val MOST_DELAY_MS = 600_000

        /** The bars fade away before their window goes. */
        private const val FADE_MS = 300L

        private val NONE: Cursor by lazy { Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none") }
    }
}
