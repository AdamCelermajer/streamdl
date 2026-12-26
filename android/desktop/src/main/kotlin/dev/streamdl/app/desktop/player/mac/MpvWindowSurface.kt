package dev.streamdl.app.desktop.player.mac

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.mac.Cocoa
import dev.streamdl.app.desktop.player.VideoSurface
import java.awt.Color
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * macOS: mpv cannot draw into a window of someone else there, so it gets to keep its own, and this puts
 * that between the app's window and the controls, tied to both. All that a picture needs (Metal, frames
 * straight from VideoToolbox, HDR, the colours and the rhythm of the screen) stays mpv's own work, and
 * no frame goes through the memory of the app.
 *
 * app's window <- mpv's window (its child, exactly over its content) <- controls (the child of that)
 *
 * The controls can be hidden: then there is nothing over the video that the system has to blend with it.
 * mpv's window takes neither mouse nor keys, so both reach the app's window then.
 */
internal class MpvWindowSurface : VideoSurface {
    override val component: Component = JPanel().apply { background = Color.BLACK }

    private var controls: ComposeDialog? = null
    private var owner: ComposeWindow? = null

    // Touched only on the main thread. mpv's window is kept alive (`retain`) while it is here.
    private var video: Pointer? = null
    private var closed = false

    init {
        // mpv puts its own icon in the Dock unless it is told that the app has one.
        NativeLibrary.getProcess().getFunction("setenv").invokeInt(arrayOf<Any>("MPVBUNDLE", "true", 1))
    }

    /** ("-1": no window of someone else.) */
    override fun whenReady(ready: (Long) -> Unit) = SwingUtilities.invokeLater { ready(-1) }

    override val mpvOptions: Map<String, String>
        get() = mapOf(
            "gpu-context" to "macvk",
            // Until it has its place it lies behind all windows, as large as it will be.
            "ontop" to "yes", "ontop-level" to "desktop", "geometry" to place(),
            "border" to "no", "keepaspect-window" to "no", "auto-window-resize" to "no",
            // The keys and the mouse belong to the controls.
            "focus-on" to "never", "cursor-passthrough" to "yes", "cursor-autohide" to "no", "drag-and-drop" to "no",
        )

    private fun place(): String {
        if (!component.isShowing) return "1280x720"
        val scale = component.graphicsConfiguration.defaultTransform.scaleX
        val at = component.locationOnScreen
        fun pixels(points: Int) = (points * scale).toInt()
        return "${pixels(component.width)}x${pixels(component.height)}+${pixels(maxOf(at.x, 0))}+${pixels(maxOf(at.y, 0))}"
    }

    override fun controls(over: ComposeDialog, owner: ComposeWindow) {
        controls = over
        this.owner = owner
        val moved = object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent) = arrange()
            override fun componentMoved(e: ComponentEvent) = arrange()
            override fun componentResized(e: ComponentEvent) = arrange()

            // (Else mpv's window can get the keys.)
            override fun componentHidden(e: ComponentEvent) {
                if (owner.isActiveApp()) owner.toFront()
                arrange()
            }
        }
        over.addComponentListener(moved)
        component.addComponentListener(moved)
        arrange()
    }

    private fun ComposeWindow.isActiveApp() = isShowing && KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow != null

    override fun onMpvWindow(handle: Long) {
        val window = Pointer(handle)
        Cocoa.pointer(window, "retain")
        Cocoa.onMain {
            if (closed) return@onMain Cocoa.send(window, "release")
            video?.let { Cocoa.send(it, "release") }
            video = window
        }
        SwingUtilities.invokeLater(::arrange)
    }

    /** Ties the windows together where that is not so (yet, or any more: a window that is hidden lets go of the others). */
    private fun arrange() {
        val app = owner?.takeIf { it.isShowing }?.windowHandle?.let(::Pointer) ?: return
        val dialog = controls?.takeIf { it.isShowing }?.windowHandle?.let(::Pointer)
        Cocoa.onMain { if (!closed) tie(app, dialog) }
    }

    private fun tie(app: Pointer, dialog: Pointer?) {
        if (!Cocoa.flag(app, "isVisible") || Cocoa.flag(app, "isMiniaturized")) return
        val video = video
        if (video != null) {
            val isNew = Cocoa.pointer(video, "parentWindow") != app
            if (isNew) {
                Cocoa.send(video, "setStyleMask:", BORDERLESS)
                Cocoa.send(video, "setHasShadow:", 0)
                Cocoa.send(video, "setCollectionBehavior:", IN_FULL_SCREEN or NOT_BY_ITSELF)
            }
            // The app's content, in the coordinates of the screen (from the bottom left).
            val place = Cocoa.rect(app, "frame")
            val content = Cocoa.rect(Cocoa.pointer(app, "contentView")!!, "frame")
            place.x += content.x
            place.y += content.y
            place.width = content.width
            place.height = content.height
            Cocoa.send(video, "setFrame:display:", place, 1)
            if (isNew) {
                Cocoa.send(video, "setLevel:", Cocoa.long(app, "level"))
                // A child moves with its window, also to the space of its own that a full screen has.
                Cocoa.send(app, "addChildWindow:ordered:", video, ABOVE)
            }
        }
        if (dialog == null || !Cocoa.flag(dialog, "isVisible")) return
        // (Else a click where they are transparent goes through them.)
        Cocoa.send(dialog, "setIgnoresMouseEvents:", 0)
        val under = video ?: app
        val parent = Cocoa.pointer(dialog, "parentWindow")
        if (parent == under) return
        parent?.let { Cocoa.send(it, "removeChildWindow:", dialog) }
        Cocoa.send(under, "addChildWindow:ordered:", dialog, ABOVE)
        // (mpv gave the keys to its window when it made it.)
        if (Cocoa.flag(Cocoa.pointer(Cocoa.type("NSApplication"), "sharedApplication")!!, "isActive")) Cocoa.send(dialog, "makeKeyWindow")
    }

    override fun close() {
        controls = null
        owner = null
        Cocoa.onMain {
            closed = true
            val window = video ?: return@onMain
            video = null
            // (mpv closes it when it has stopped.)
            Cocoa.pointer(window, "parentWindow")?.let { Cocoa.send(it, "removeChildWindow:", window) }
            Cocoa.send(window, "orderOut:", null)
            Cocoa.send(window, "release")
        }
    }

    /** AppKit's NSWindow.OrderingMode, StyleMask and CollectionBehavior. */
    private companion object {
        const val ABOVE = 1L
        const val BORDERLESS = 0L
        const val IN_FULL_SCREEN = 1L shl 8
        const val NOT_BY_ITSELF = 1L shl 6
    }
}
