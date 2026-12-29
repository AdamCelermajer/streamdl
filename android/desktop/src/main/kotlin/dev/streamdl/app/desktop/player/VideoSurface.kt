package dev.streamdl.app.desktop.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.desktop.player.linux.WaylandSurface
import dev.streamdl.app.desktop.player.mac.MpvWindowSurface
import java.awt.Canvas
import java.awt.Color
import java.awt.Component
import javax.swing.SwingUtilities

/**
 * Where mpv shows the picture: a part of the app's window that belongs to the system, so that the
 * picture goes straight to the screen (no copy, and HDR stays HDR). One for each open player.
 */
internal interface VideoSurface {
    /**
     * What lies in the app's window; the controls are put exactly over it. While they are hidden the
     * mouse over the picture has to reach this.
     */
    val component: Component

    /** Calls [ready] once, when there is something to draw into, with its handle: mpv's option `wid`. [NONE]: there never will be. Window's thread. */
    fun whenReady(ready: (handle: Long) -> Unit)

    /** What mpv has to be told beside `wid` to draw here. */
    val mpvOptions: Map<String, String> get() = emptyMap()

    /** The controls got their window [over], which belongs to the app's window [owner] and lies over [component]. */
    fun controls(over: ComposeDialog, owner: ComposeWindow) = Unit

    /** Once they are shown it keeps the controls in their place itself. */
    val placesControls: Boolean get() = false

    /** It has to know of the window mpv makes for itself ([onMpvWindow]). */
    val asksForMpvWindow: Boolean get() = false

    /** mpv has made a window of its own, with this handle. Any thread. */
    fun onMpvWindow(handle: Long) = Unit

    /** There is no window for the controls: it draws them itself ([drawControls]). */
    val drawsControls: Boolean get() = false
    fun drawControls(mpv: Mpv, content: @Composable () -> Unit, touched: () -> Unit, press: (Int) -> Unit) = Unit

    /** The window of the controls was shown or hidden. */
    fun controlsShown(shown: Boolean) = Unit

    /** What mpv draws into is about to be destroyed, for instance with the app's window: [stop] returns when it has let go. */
    fun beforeItGoes(stop: () -> Unit) = Unit

    /** The player is going away, and mpv with it (it is still being stopped). */
    fun close() = Unit

    companion object {
        const val NONE = 0L
    }
}

/** The surface for this system. */
internal fun videoSurface(): VideoSurface = when {
    Os.current == Os.MAC -> MpvWindowSurface()
    Os.current == Os.LINUX && WaylandSurface.wanted -> WaylandSurface()
    else -> CanvasSurface()
}

/** A window of its own inside the app's: Windows and X11 give one to every AWT canvas. */
private class CanvasSurface : VideoSurface {
    private var ready: ((Long) -> Unit)? = null
    private var stop: () -> Unit = {}

    /** (Its window is one of X11, also where the screen is Wayland's.) */
    override val mpvOptions = if (Os.current == Os.LINUX) mapOf("gpu-context" to "x11vk,x11egl") else emptyMap()

    override val component = object : Canvas() {
        init {
            background = Color.BLACK
            ignoreRepaint = true
        }

        override fun addNotify() {
            super.addNotify()
            check()
        }

        override fun removeNotify() {
            stop()
            super.removeNotify()
        }
    }

    override fun whenReady(ready: (Long) -> Unit) {
        this.ready = ready
        // (It can be on the screen already.)
        SwingUtilities.invokeLater(::check)
    }

    /**
     * On Windows the mouse belongs to mpv's window in this one, as long as that takes any. (On X11
     * what a window has no use for goes to the one around it.)
     */
    override fun controlsShown(shown: Boolean) {
        if (shown || Os.current != Os.WINDOWS || !component.isDisplayable) return
        val inner = WinUser.WNDENUMPROC { window, _ -> true.also { WindowInput.instance.EnableWindow(window, false) } }
        User32.INSTANCE.EnumChildWindows(WinDef.HWND(Native.getComponentPointer(component)), inner, null)
    }

    /** (Not in jna-platform.) */
    @Suppress("FunctionName")
    private interface WindowInput : StdCallLibrary {
        fun EnableWindow(window: WinDef.HWND, on: Boolean): Boolean

        companion object {
            val instance: WindowInput by lazy { Native.load("user32", WindowInput::class.java) }
        }
    }

    override fun beforeItGoes(stop: () -> Unit) {
        this.stop = stop
    }

    override fun close() {
        ready = null
    }

    private fun check() {
        if (component.isDisplayable) ready?.also { ready = null }?.invoke(Native.getComponentID(component))
    }
}
