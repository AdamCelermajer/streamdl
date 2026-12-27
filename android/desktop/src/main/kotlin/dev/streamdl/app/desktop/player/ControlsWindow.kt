package dev.streamdl.app.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.PlayerMenu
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
    private var openMenu by mutableStateOf<PlayerMenu?>(null)
    var menu: PlayerMenu?
        get() = openMenu
        set(value) {
            openMenu = value
            touched()
        }

    /** Moves the choice in the open menu to the next one (true) or the one before. */
    var step: (Boolean) -> Unit = {}

    /** Something in them is being dragged. */
    var held = false
        set(value) {
            field = value
            touched()
        }

    private val picture = surface.component
    private val dialog = ComposeDialog(owner, Dialog.ModalityType.MODELESS)
    private var touchedAt = monotonicMillis()
    private var closed = false

    private val placed = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) = follow("resized")
        override fun componentMoved(e: ComponentEvent) = follow("moved")
        override fun componentShown(e: ComponentEvent) = follow()
    }
    private val moved = object : HierarchyBoundsAdapter() {
        override fun ancestorMoved(e: HierarchyEvent) = follow("up-moved")
        override fun ancestorResized(e: HierarchyEvent) = follow("up-resized")
    }
    private val mouse = object : MouseAdapter() {
        override fun mouseMoved(e: MouseEvent) = at(e.locationOnScreen)
        override fun mouseDragged(e: MouseEvent) = at(e.locationOnScreen)
        override fun mousePressed(e: MouseEvent) {
            touched()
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
        dialog.setContent { StreamDlTheme { PlayerControls(player, this@ControlsWindow) } }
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
        if (shown && rests && openMenu == null && !held && monotonicMillis() - touchedAt > SHOWN_MS) shown = false
        if (player.mpv.watched != shown) {
            player.mpv.watched = shown
            // (Subtitles make room for the bar.)
            player.mpv.setAll(mapOf("sub-pos" to if (shown) "88" else "100"))
        }
        // What shows without the bars.
        val other = !rests || ui.buffering || player.episodes.nextUp.state.value.card != null || player.episodes.skipIntro.run { offered && fresh }
        there(shown || other)
    }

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

    private fun follow(from: String = "") {
        if (closed || !isThere || !picture.isShowing || picture.width <= 0) return
        val place = Rectangle(picture.locationOnScreen, picture.size)
        System.err.println("FOLLOW ${System.currentTimeMillis() % 100000} $from place=${place.x},${place.y},${place.width},${place.height} dialog=${dialog.bounds.run { "$x,$y,$width,$height" }} window=${owner.bounds.run { "$x,$y,$width,$height" }} insets=${owner.insets.top} state=${owner.extendedState}")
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
        val to = target ?: receiver(dialog)?.also { target = it } ?: return
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(to, KeyEvent(to, e.id, e.`when`, e.modifiersEx, e.keyCode, e.keyChar, e.keyLocation))
    }

    private var target: Component? = null

    private fun receiver(component: Component): Component? =
        component.takeIf { it.keyListeners.isNotEmpty() } ?: (component as? Container)?.components?.firstNotNullOfOrNull(::receiver)

    fun close() {
        if (closed) return
        closed = true
        picture.removeComponentListener(placed)
        picture.removeHierarchyBoundsListener(moved)
        dialog.dispose()
    }

    private companion object {
        const val SHOWN_MS = 2500L

        /** The bars fade away before their window goes. */
        const val FADE_MS = 300L

        val NONE: Cursor by lazy { Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none") }
    }
}
