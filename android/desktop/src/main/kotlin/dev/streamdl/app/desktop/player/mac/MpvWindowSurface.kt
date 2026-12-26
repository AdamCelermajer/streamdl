package dev.streamdl.app.desktop.player.mac

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.mac.Cocoa
import dev.streamdl.app.desktop.player.VideoSurface
import java.awt.Color
import java.awt.Component
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * macOS: mpv cannot draw into a window of someone else there, so it gets to keep its own, and this puts
 * that between the app's window and the controls, tied to both. All that a picture needs (Metal, frames
 * straight from VideoToolbox, HDR, the colours and the rhythm of the screen) stays mpv's own work.
 *
 * app's window <- controls (its child) <- mpv's window (their child, below them)
 */
internal class MpvWindowSurface : VideoSurface {
    override val component: Component = JPanel().apply { background = Color.BLACK }

    private var controls: ComposeDialog? = null
    private var owner: ComposeWindow? = null

    // Touched only on the main thread. Each is kept alive (`retain`) while it is here.
    private var over: Pointer? = null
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
        }
        over.addComponentListener(moved)
        arrange()
    }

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

    /** Ties the windows together where that is not so (yet, or any more: a minimized window lets go of its children). */
    private fun arrange() {
        val controls = controls?.takeIf { it.isShowing } ?: return
        val owner = owner?.takeIf { it.isShowing } ?: return
        val app = Pointer(owner.windowHandle)
        val dialog = Pointer(controls.windowHandle)
        Cocoa.onMain { if (!closed) tie(app, dialog) }
    }

    private fun tie(app: Pointer, dialog: Pointer) {
        if (over == null) over = Cocoa.pointer(dialog, "retain")
        if (!Cocoa.flag(app, "isVisible") || !Cocoa.flag(dialog, "isVisible")) return
        // A child moves with its window, also to the space of its own that a full screen has.
        if (Cocoa.pointer(dialog, "parentWindow") != app) Cocoa.send(app, "addChildWindow:ordered:", dialog, ABOVE)
        // (Else a click where they are transparent goes through them.)
        Cocoa.send(dialog, "setIgnoresMouseEvents:", 0)
        val video = video ?: return
        val place = Cocoa.rect(dialog, "frame")
        if (Cocoa.pointer(video, "parentWindow") == dialog) return Cocoa.send(video, "setFrame:display:", place, 1)
        Cocoa.send(video, "setStyleMask:", BORDERLESS)
        Cocoa.send(video, "setHasShadow:", 0)
        Cocoa.send(video, "setCollectionBehavior:", IN_FULL_SCREEN or NOT_BY_ITSELF)
        Cocoa.send(video, "setFrame:display:", place, 1)
        Cocoa.send(video, "setLevel:", Cocoa.long(dialog, "level"))
        Cocoa.send(dialog, "addChildWindow:ordered:", video, BELOW)
        if (Cocoa.flag(Cocoa.pointer(Cocoa.type("NSApplication"), "sharedApplication")!!, "isActive")) Cocoa.send(dialog, "makeKeyWindow")
    }

    override fun close() {
        controls = null
        owner = null
        Cocoa.onMain {
            closed = true
            video?.let {
                over?.let { dialog -> Cocoa.send(dialog, "removeChildWindow:", it) }
                // (mpv closes it when it has stopped.)
                Cocoa.send(it, "orderOut:", null)
                Cocoa.send(it, "release")
            }
            over?.let { Cocoa.send(it, "release") }
            video = null
            over = null
        }
    }

    /** AppKit's NSWindow.OrderingMode, StyleMask and CollectionBehavior. */
    private companion object {
        const val ABOVE = 1L
        const val BELOW = -1L
        const val BORDERLESS = 0L
        const val IN_FULL_SCREEN = 1L shl 8
        const val NOT_BY_ITSELF = 1L shl 6
    }
}
