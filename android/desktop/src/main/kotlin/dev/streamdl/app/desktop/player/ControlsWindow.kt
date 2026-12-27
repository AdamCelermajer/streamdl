package dev.streamdl.app.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.desktop.AtTheDesk
import dev.streamdl.app.desktop.comeForward
import dev.streamdl.app.desktop.takesKeys
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.ui.theme.StreamDlTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dialog
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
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

    /** The key that has opened it was let go: from then on it closes it. */
    private var letGo = true

    fun open(menu: BarMenu?, byKey: Boolean = false) {
        openedByKey = byKey
        letGo = !byKey
        open = menu
        touched()
    }

    /** [open] as the keys of the player know it. */
    var menu: PlayerMenu?
        get() = open?.of
        set(value) {
            // (Sound alone has no subtitles.)
            if (value != null && player.session.live.sound) return
            open(BarMenu.entries.firstOrNull { it.of == value }, byKey = true)
        }

    /** A key that moves about in the open menu. It goes there as it is: the menu knows what each of them does. */
    @Suppress("UNUSED_PARAMETER")
    fun step(forward: Boolean) {
        (EventQueue.getCurrentEvent() as? KeyEvent)?.let(::pass)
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
    private val mouse = object : MouseAdapter() {
        override fun mouseMoved(e: MouseEvent) = at(e.locationOnScreen)
        override fun mouseDragged(e: MouseEvent) = at(e.locationOnScreen)
        override fun mousePressed(e: MouseEvent) {
            touched()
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
        dialog.setContent { AtTheDesk(window = null, keys = false) { StreamDlTheme { PlayerControls(player, this@ControlsWindow) } } }
        surface.controls(dialog, owner)
        picture.addComponentListener(placed)
        picture.addHierarchyBoundsListener(moved)
        for (one in listOf(picture, dialog)) {
            one.addMouseListener(mouse)
            one.addMouseMotionListener(mouse)
            one.addMouseWheelListener(mouse)
        }
        there(true)
    }

    fun isShown() = shown
    fun isWindow(component: Component) = component === dialog

    /** A key or the mouse: they come up, and stay for a while. */
    fun touched() {
        if (closed) return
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
            delayOf = null
        }
        player.mpv.watched = shown
        // (Subtitles make room for the bar.)
        val place = if (shown) (100 - 100 * SUBTITLE_ROOM / picture.height.coerceAtLeast(1)).coerceIn(60, 100) else 100
        if (place != subtitlePlace) {
            subtitlePlace = place
            player.mpv.setAll(mapOf("sub-pos" to place.toString()))
        }
        // What shows without the bars.
        val other = !rests || ui.buffering || player.episodes.nextUp.state.value.card != null || player.episodes.skipIntro.run { offered && fresh }
        there(shown || other)
    }

    private var subtitlePlace = 100
    private var isThere = false

    private fun there(wanted: Boolean) {
        if (wanted == isThere || closed) return
        isThere = wanted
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

    private fun follow() {
        if (closed || !isThere || !picture.isShowing || picture.width <= 0) return
        val place = Rectangle(picture.locationOnScreen, picture.size)
        if (dialog.bounds != place && !(surface.placesControls && dialog.isVisible)) dialog.bounds = place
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
        if (open != null && e.keyCode == KeyEvent.VK_C) {
            if (e.id == KeyEvent.KEY_RELEASED) letGo = true
            else if (e.id == KeyEvent.KEY_PRESSED && letGo) if (open == BarMenu.Subtitles) open(null) else menu = PlayerMenu.SUBTITLES
            return
        }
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

    private companion object {
        const val SHOWN_MS = 2500L

        /** What the bar takes of the picture's height, with the time over the mouse. */
        const val SUBTITLE_ROOM = 96
        const val MOST_DELAY_MS = 600_000

        /** The bars fade away before their window goes. */
        const val FADE_MS = 300L

        val NONE: Cursor by lazy { Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none") }
    }
}
