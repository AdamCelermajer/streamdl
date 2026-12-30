package dev.streamdl.app.desktop.player.mac

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.mac.Cocoa
import dev.streamdl.app.desktop.mac.MacApp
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

    override val placesControls get() = true
    override val asksForMpvWindow get() = true

    // The window's thread of Java.
    private var controls: ComposeDialog? = null
    private var owner: ComposeWindow? = null

    // The main thread. Each window is kept alive (`retain`) while it is here.
    private var app: Pointer? = null
    private var video: Pointer? = null
    private var dialog: Pointer? = null
    private var changes: Cocoa.Observer? = null
    private var closed = false

    init {
        // mpv puts its own icon in the Dock unless it is told that the app has one.
        setEnvironment("MPVBUNDLE", "true")
    }

    private fun setEnvironment(name: String, value: String) = NativeLibrary.getProcess().getFunction("setenv").invokeInt(arrayOf<Any>(name, value, 1))

    override fun whenReady(ready: (Long) -> Unit) = Cocoa.onMain {
        val graphics = graphics
        // (With an Intel processor they say that they know argument buffers, and end the program that uses them.)
        if (isVirtual) setEnvironment("MVK_CONFIG_USE_METAL_ARGUMENT_BUFFERS", "0")
        brightScreen = hasBrightScreen()
        // ("-1": no window of someone else.)
        SwingUtilities.invokeLater { ready(if (graphics == null) VideoSurface.NONE else -1) }
    }

    @Volatile
    private var brightScreen = false

    /** One that can show more than white: HDR goes to it as it is, and macOS fits it to what the screen can do at the moment. */
    private fun hasBrightScreen(): Boolean {
        val screens = Cocoa.pointer(Cocoa.type("NSScreen"), "screens") ?: return false
        return (0 until Cocoa.long(screens, "count")).any { i -> Cocoa.double(Cocoa.pointer(screens, "objectAtIndex:", i)!!, "maximumPotentialExtendedDynamicRangeColorComponentValue") > 1.0 }
    }

    override val mpvOptions: Map<String, String>
        get() = mapOf(
            "gpu-context" to "macvk",
            // (mpv does not ask the screen here: "auto" would be no.)
            "target-colorspace-hint" to if (brightScreen) "yes" else "no",
            // Until it has its place it lies behind all windows, as large as it will be.
            "ontop" to "yes", "ontop-level" to "desktop", "geometry" to place(),
            "border" to "no", "keepaspect-window" to "no", "auto-window-resize" to "no",
            // The keys and the mouse belong to the controls.
            "focus-on" to "never", "cursor-passthrough" to "yes", "cursor-autohide" to "no", "drag-and-drop" to "no",
        ) + if (isVirtual) FEW_TEXTURES else emptyMap()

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
        over.addComponentListener(object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent) = lookAgain()
            override fun componentHidden(e: ComponentEvent) = lookAgain()
        })
        component.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = lookAgain()
        })
        lookAgain()
    }

    override fun onMpvWindow(handle: Long) {
        val window = Pointer(handle).retained()
        Cocoa.onMain {
            video?.release()
            video = window
            if (closed) letGo() else arrange()
        }
    }

    private fun lookAgain() {
        val app = owner?.takeIf { it.isShowing }?.windowHandle?.let { Pointer(it).retained() } ?: return
        val dialog = controls?.takeIf { it.isShowing }?.windowHandle?.let { Pointer(it).retained() }
        Cocoa.onMain {
            this.app?.release()
            this.dialog?.release()
            this.app = app
            this.dialog = dialog
            if (closed) return@onMain letGo()
            // Told while it happens: at the edge of a window that is made larger nothing lags behind.
            if (changes == null) changes = Cocoa.Observer(app, "NSWindowDidResizeNotification", "NSWindowDidEnterFullScreenNotification", "NSWindowDidExitFullScreenNotification", "NSWindowDidDeminiaturizeNotification") { arrange() }
            arrange()
        }
    }

    /** Puts the windows on each other and ties them where that is not so (yet, or any more: a window that is hidden lets go of the others). */
    private fun arrange() {
        val app = app?.takeIf { Cocoa.flag(it, "isVisible") && !Cocoa.flag(it, "isMiniaturized") } ?: return
        // The app's content, in the coordinates of the screen (from the bottom left).
        val place = Cocoa.rect(app, "frame")
        val content = Cocoa.rect(Cocoa.pointer(app, "contentView")!!, "frame")
        place.x += content.x
        place.y += content.y
        place.width = content.width
        place.height = content.height

        val video = video
        if (video != null) {
            val isNew = Cocoa.pointer(video, "parentWindow") != app
            if (isNew) {
                Cocoa.neverTakesKeys(video)
                Cocoa.staysInPlace(video)
                Cocoa.send(video, "setStyleMask:", BORDERLESS)
                Cocoa.send(video, "setIgnoresMouseEvents:", 1)
            }
            // As the app's window: that can be a small one over everything.
            Cocoa.send(video, "setLevel:", Cocoa.long(app, "level"))
            val everywhere = Cocoa.long(app, "collectionBehavior") and MacApp.EVERYWHERE == MacApp.EVERYWHERE
            if (everywhere != isSmall || isNew) {
                if (everywhere || isSmall) roundCorners(video, everywhere)
                isSmall = everywhere
                behave(video)
            }
            Cocoa.send(video, "setFrame:display:", place, 1)
            // A child moves with its window, also to the space of its own that a full screen has.
            if (isNew) {
                Cocoa.send(app, "addChildWindow:ordered:", video, ABOVE)
                // (mpv made its window the first one when it opened it.)
                if (Cocoa.flag(Cocoa.pointer(Cocoa.type("NSApplication"), "sharedApplication")!!, "isActive")) {
                    // (macOS ends a program that does this with a window that says no: one behind a dialog does.)
                    if (Cocoa.flag(app, "canBecomeMainWindow")) Cocoa.send(app, "makeMainWindow")
                    Cocoa.send(app, "makeKeyWindow")
                }
            }
        }

        val dialog = dialog?.takeIf { Cocoa.flag(it, "isVisible") } ?: return
        // (That of the small window is pulled at by the mouse, through Java: only Java places them there.)
        if (!isSmall) Cocoa.send(dialog, "setFrame:display:", place, 1)
        video?.let {
            Cocoa.send(dialog, "setLevel:", Cocoa.long(it, "level"))
            // (Java sets its own again when it shows it.)
            if (Cocoa.long(dialog, "collectionBehavior") != behavior) behave(dialog)
        }
        // (Else a click where they are transparent goes through them.)
        Cocoa.send(dialog, "setIgnoresMouseEvents:", 0)
        val under = video ?: app
        val parent = Cocoa.pointer(dialog, "parentWindow")
        if (parent == under) return
        parent?.let { Cocoa.send(it, "removeChildWindow:", dialog) }
        Cocoa.send(under, "addChildWindow:ordered:", dialog, ABOVE)
    }

    /** The app's window is a small one over everything. */
    private var isSmall = false

    private val behavior get() = (if (isSmall) MacApp.EVERYWHERE else IN_FULL_SCREEN) or NOT_BY_ITSELF
    private fun behave(window: Pointer) = MacApp.liesOver(window, isSmall, behavior)

    /** As those of the small window it lies on. */
    private fun roundCorners(video: Pointer, on: Boolean) {
        val layer = Cocoa.pointer(Cocoa.pointer(video, "contentView") ?: return, "layer") ?: return
        Cocoa.send(video, "setOpaque:", if (on) 0 else 1)
        Cocoa.send(video, "setBackgroundColor:", Cocoa.pointer(Cocoa.type("NSColor"), if (on) "clearColor" else "blackColor"))
        Cocoa.send(layer, "setCornerRadius:", if (on) MacApp.CORNER else 0.0)
        Cocoa.send(layer, "setMasksToBounds:", if (on) 1 else 0)
    }

    override fun close() {
        controls = null
        owner = null
        Cocoa.onMain {
            closed = true
            letGo()
        }
    }

    private fun letGo() {
        changes?.close()
        // (mpv closes it when it has stopped.)
        video?.let { window ->
            Cocoa.pointer(window, "parentWindow")?.let { Cocoa.send(it, "removeChildWindow:", window) }
            Cocoa.send(window, "orderOut:", null)
        }
        for (window in listOf(video, dialog, app)) window?.release()
        changes = null
        video = null
        dialog = null
        app = null
    }

    private fun Pointer.retained(): Pointer = Cocoa.retain(this)
    private fun Pointer.release() = Cocoa.release(this)

    /** AppKit's NSWindow.OrderingMode, StyleMask and CollectionBehavior. */
    private companion object {
        const val ABOVE = 1L
        const val BORDERLESS = 0L
        const val IN_FULL_SCREEN = 1L shl 8
        const val NOT_BY_ITSELF = 1L shl 6

        /** What Metal draws with. Null: there is none, and mpv cannot show anything. */
        val graphics: String? by lazy {
            runCatching {
                val metal = NativeLibrary.getInstance("/System/Library/Frameworks/Metal.framework/Metal")
                val device = metal.getFunction("MTLCreateSystemDefaultDevice").invokePointer(emptyArray()) ?: return@lazy null
                Cocoa.pointer(Cocoa.pointer(device, "name")!!, "UTF8String")!!.getString(0, "UTF-8")
            }.getOrNull()
        }

        /** The graphics of a Mac that runs in another one. They end the program at some things the real ones can do. */
        val isVirtual get() = "Paravirtual" in graphics.orEmpty()

        /** (At textures that are filled by the processor.) */
        val FEW_TEXTURES = mapOf("profile" to "fast", "tone-mapping" to "clip", "gamut-mapping-mode" to "clip")
    }
}
