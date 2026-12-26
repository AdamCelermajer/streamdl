package dev.streamdl.app.desktop.player

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.theme.StreamDlTheme
import java.awt.Dialog
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyBoundsAdapter
import java.awt.event.HierarchyEvent
import javax.swing.SwingUtilities

/**
 * The player over the app's window: mpv draws into a [VideoSurface]. Nothing of Compose can be drawn
 * over that, so the controls are in a transparent window that always lies exactly over it.
 */
@Composable
internal fun PlayerPane(request: PlayRequest, window: ComposeWindow, windowState: WindowState, onClose: () -> Unit) {
    val surface = remember { videoSurface() }
    val close by rememberUpdatedState(onClose)
    var playback by remember { mutableStateOf<Pair<Mpv, Playback>?>(null) }
    var broken by remember { mutableStateOf(false) }

    SwingPanel(background = Color.Black, factory = { surface.component }, modifier = Modifier.fillMaxSize())

    DisposableEffect(surface) {
        surface.whenReady { handle ->
            try {
                val mpv = Mpv(handle, surface.mpvOptions, surface::onMpvWindow)
                playback = mpv to Playback(request, mpv) { close() }
            } catch (e: LinkageError) {
                broken = true
            } catch (e: IllegalStateException) {
                broken = true
            }
        }
        onDispose {
            playback?.second?.close()
            surface.close()
        }
    }
    val fullScreen = remember { FullScreen(windowState) }
    DisposableEffect(Unit) { onDispose(fullScreen::leave) }

    Over(surface, window) {
        val (mpv, video) = playback ?: return@Over PlayerControls(null, MpvState(), null, fullScreen, if (broken) "The player is missing." else null, onClose)
        val state by mpv.state.collectAsState()
        LaunchedEffect(video) { video.open() }
        LaunchedEffect(video) { mpv.state.collect(video::onState) }
        PlayerControls(video, state, mpv, fullScreen, video.error, video::close)
    }
}

internal class FullScreen(private val state: WindowState) {
    private var before = state.placement
    val on get() = state.placement == WindowPlacement.Fullscreen

    fun toggle() {
        if (on) return leave()
        before = state.placement
        state.placement = WindowPlacement.Fullscreen
    }

    fun leave() {
        if (on) state.placement = before
    }
}

/** [content] in a transparent window that lies over [surface] and moves with it. */
@Composable
private fun Over(surface: VideoSurface, owner: ComposeWindow, content: @Composable () -> Unit) {
    val below = surface.component
    val current by rememberUpdatedState(content)
    DisposableEffect(below, owner) {
        val dialog = ComposeDialog(owner, Dialog.ModalityType.MODELESS)
        dialog.isUndecorated = true
        dialog.isTransparent = true
        dialog.setContent { StreamDlTheme { current() } }
        surface.controls(dialog, owner)
        fun follow() {
            if (!below.isShowing || below.width <= 0) return
            val place = Rectangle(below.locationOnScreen, below.size)
            if (dialog.bounds != place && !(surface.placesControls && dialog.isVisible)) dialog.bounds = place
            if (!dialog.isVisible) {
                dialog.isVisible = true
                dialog.toFront()
                dialog.requestFocus()
            }
        }
        val sized = object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = follow()
            override fun componentMoved(e: ComponentEvent) = follow()
            override fun componentShown(e: ComponentEvent) = follow()
        }
        val moved = object : HierarchyBoundsAdapter() {
            override fun ancestorMoved(e: HierarchyEvent) = follow()
            override fun ancestorResized(e: HierarchyEvent) = follow()
        }
        below.addComponentListener(sized)
        below.addHierarchyBoundsListener(moved)
        SwingUtilities.invokeLater(::follow)
        onDispose {
            below.removeComponentListener(sized)
            below.removeHierarchyBoundsListener(moved)
            dialog.dispose()
            owner.requestFocus()
        }
    }
}
