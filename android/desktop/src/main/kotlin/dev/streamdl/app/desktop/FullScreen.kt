package dev.streamdl.app.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import dev.streamdl.app.desktop.mac.MacApp
import java.awt.Window

/** The window over the whole screen, and back. Window's thread only. */
internal class FullScreen(private val state: WindowState, private val window: Window) {
    private var before = state.placement

    /** Windows: puts the window back as it was. Null: it is no full screen. */
    private var back by mutableStateOf<(() -> Unit)?>(null)
    val on get() = back != null || state.placement == WindowPlacement.Fullscreen

    fun toggle() {
        if (on) return leave()
        when (Os.current) {
            Os.MAC -> MacApp.toggleFullScreen()
            Os.WINDOWS -> {
                AppWindow.isCovering = true
                back = Windows.coverScreen(window)
            }
            Os.LINUX -> {
                before = state.placement
                state.placement = WindowPlacement.Fullscreen
            }
        }
    }

    fun leave() {
        if (!on) return
        when (Os.current) {
            Os.MAC -> MacApp.toggleFullScreen()
            Os.WINDOWS -> {
                back?.invoke()
                back = null
                AppWindow.isCovering = false
            }
            Os.LINUX -> state.placement = before
        }
    }
}
