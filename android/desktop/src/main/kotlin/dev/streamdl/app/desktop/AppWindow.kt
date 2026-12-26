package dev.streamdl.app.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import dev.streamdl.app.platform.KeyValueStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.awt.Rectangle
import org.jetbrains.skia.Image as SkiaImage

/**
 * The app's window. Closed while something downloads, the app goes on with an icon beside the clock,
 * and ends by itself afterwards.
 */
internal object AppWindow {
    private var open by mutableStateOf(true)

    private var quitting by mutableStateOf(false)

    /** Goes up with each wish to see the window. */
    private var wished by mutableIntStateOf(0)

    /** Goes up when the window has to be made anew, after an error in it. */
    private var made by mutableIntStateOf(0)

    /** The window opens again, or comes to the front. Any thread. */
    fun show() {
        open = true
        wished++
    }

    /** Ends the app, also while something downloads: that goes on at the next start. Any thread. */
    fun quit() {
        quitting = true
    }

    /** Until the app ends. */
    fun run(platform: DesktopPlatform, content: @Composable FrameWindowScope.(WindowState) -> Unit) {
        val errors = Errors()
        do {
            val error = runCatching { application(exitProcessOnExit = false) { App(platform, errors, content) } }.exceptionOrNull()
        } while (error != null && errors.goesOn("app", error))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun ApplicationScope.App(platform: DesktopPlatform, errors: Errors, content: @Composable FrameWindowScope.(WindowState) -> Unit) {
        val settings = remember { platform.settings("window") }
        val icon = remember { icon(platform) }
        val state = remember { stateOf(WindowPlace.read(settings)) }
        val withTray = remember { isTraySupported }

        LaunchedEffect(Unit) {
            // (Or: nobody sees the app any more, and it has nothing left to do.)
            snapshotFlow { quitting to open }.combine(platform.downloads.busy) { (quitting, open), busy -> quitting || (!open && !busy) }.first { it }
            exitApplication()
        }
        if (withTray) {
            val busy by platform.downloads.busy.collectAsState()
            if (!open || (busy && state.isMinimized)) TrayIcon(platform, icon)
        }
        if (!open) return
        val handler = remember {
            WindowExceptionHandlerFactory {
                WindowExceptionHandler { error ->
                    // (Most likely it is the page of this video, and it would come back with the new window.)
                    platform.playing.value = null
                    if (errors.goesOn("window", error)) made++ else exitApplication()
                }
            }
        }
        CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides handler) {
            key(made) {
                Window(
                    onCloseRequest = {
                        platform.playing.value = null
                        if (withTray && platform.downloads.active.value) open = false else exitApplication()
                    },
                    state = state,
                    title = "StreamDL",
                    icon = icon,
                ) {
                    DisposableEffect(window) {
                        platform.window = window
                        onDispose { platform.window = null }
                    }
                    LaunchedEffect(Unit) {
                        val before = wished
                        snapshotFlow { wished }.collect {
                            if (it == before) return@collect
                            state.isMinimized = false
                            window.toFront()
                            window.requestFocus()
                        }
                    }
                    LaunchedEffect(Unit) { keepPlace(state, settings) }
                    content(state)
                }
            }
        }
    }

    @Composable
    private fun ApplicationScope.TrayIcon(platform: DesktopPlatform, icon: Painter?) {
        val tray = rememberTrayState()
        val downloads = {
            platform.openDownloadsRequest.value = true
            show()
        }
        Tray(icon ?: return, tray, tooltip = "StreamDL", onAction = downloads) {
            Item("Open", onClick = ::show)
            Item("Quit", onClick = ::quit)
        }
        LaunchedEffect(tray) {
            platform.downloads.finished.collect { tray.sendNotification(Notification("Downloaded", it, Notification.Type.Info)) }
        }
    }

    private fun icon(platform: DesktopPlatform): Painter? =
        runCatching { platform.picture("mark")?.let { BitmapPainter(SkiaImage.makeFromEncoded(it).toComposeImageBitmap()) } }.getOrNull()

    private fun stateOf(place: WindowPlace): WindowState {
        val usual = WindowPlace.usualSize()
        return WindowState(
            placement = if (place.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = place.bounds?.run { WindowPosition(x.dp, y.dp) } ?: WindowPosition(Alignment.Center),
            size = place.bounds?.run { DpSize(width.dp, height.dp) } ?: DpSize(usual.width.dp, usual.height.dp),
        )
    }

    /** Keeps where the window is. (Not the full screen of a video, and not the size of a maximised window.) */
    private suspend fun keepPlace(state: WindowState, settings: KeyValueStore) {
        var bounds = WindowPlace.read(settings).bounds
        // What the system made of the place it was given (some take a few pixels off each time): not the user's doing.
        var given: Triple<WindowPlacement, WindowPosition, DpSize>? = null
        snapshotFlow { Triple(state.placement, state.position, state.size).takeUnless { state.isMinimized || state.placement == WindowPlacement.Fullscreen } }.collectLatest { now ->
            val (placement, position, size) = now ?: return@collectLatest
            delay(SETTLED_MS)
            if (given == null) given = now
            if (now == given) return@collectLatest
            given = Triple(WindowPlacement.Fullscreen, position, size) // (from here on every place counts)
            if (placement == WindowPlacement.Floating && position is WindowPosition.Absolute) {
                bounds = Rectangle(position.x.value.toInt(), position.y.value.toInt(), size.width.value.toInt(), size.height.value.toInt())
            }
            WindowPlace(bounds, placement == WindowPlacement.Maximized).save(settings)
        }
    }

    /** An error is written down and the app goes on, unless they come one after the other. */
    private class Errors {
        private val times = ArrayDeque<Long>()

        fun goesOn(where: String, error: Throwable): Boolean {
            CrashLog.write(where, error)
            val now = System.nanoTime() / 1_000_000
            times.addLast(now)
            while (now - times.first() > SOON_MS) times.removeFirst()
            return times.size < TOO_MANY
        }
    }

    private const val SETTLED_MS = 500L
    private const val SOON_MS = 20_000L
    private const val TOO_MANY = 4
}
