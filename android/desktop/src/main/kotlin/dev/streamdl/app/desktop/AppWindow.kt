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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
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
import dev.streamdl.app.desktop.linux.DBus
import dev.streamdl.app.desktop.linux.Notices
import dev.streamdl.app.platform.KeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import org.jetbrains.skia.Image as SkiaImage

/**
 * The app's window. Closed while something downloads, the app goes on with an icon beside the clock,
 * and ends by itself afterwards. A desktop without such icons shows a notification for it ([Notices]).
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
        LaunchedEffect(Unit) {
            snapshotFlow { open && !state.isMinimized }.collect { inSight ->
                platform.inSight.value = inSight
                // What moves on a page (a ring that turns) would be drawn while it is minimised, too. (The player hides the screens itself.)
                val window = platform.window as? ComposeWindow ?: return@collect
                if (platform.playing.value != null || window.contentPane.isVisible == inSight) return@collect
                window.contentPane.isVisible = inSight
                if (inSight) window.focusScreens()
            }
        }
        if (withTray) {
            val busy by platform.downloads.busy.collectAsState()
            if (!open || (busy && state.isMinimized)) TrayIcon(platform, icon)
        }
        val notices by produceState<Notices?>(null) {
            if (Os.current == Os.LINUX && !withTray) value = withContext(Dispatchers.IO) { Notices.of(DBus.session(), downloads(platform), ::quit) }
        }
        if (!open) notices?.let { LaunchedEffect(it) { standFor(platform, it) } }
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
                        // (At once: not first the pages behind a video that is still open.)
                        if (Os.current != Os.MAC) platform.window?.isVisible = false
                        platform.playing.value = null
                        if ((withTray || notices != null) && platform.downloads.active.value) open = false else exitApplication()
                    },
                    state = state,
                    title = "StreamDL",
                    icon = icon,
                ) {
                    DisposableEffect(window) {
                        platform.window = window
                        // No white window before the first picture, and no white edge while it changes its size.
                        darken(window)
                        if (Os.current == Os.WINDOWS) whenThere(window) { Windows.darkenTitle(window, BACKGROUND) }
                        onDispose {
                            platform.window = null
                            isCovering = false
                        }
                    }
                    LaunchedEffect(Unit) {
                        val before = wished
                        snapshotFlow { wished }.collect {
                            if (it == before) return@collect
                            state.isMinimized = false
                            window.toFront()
                            window.focusScreens()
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
        Tray(icon ?: return, tray, tooltip = "StreamDL", onAction = downloads(platform)) {
            Item("Open", onClick = ::show)
            Item("Quit", onClick = ::quit)
        }
        LaunchedEffect(tray) {
            platform.downloads.finished.collect { tray.sendNotification(Notification("Downloaded", it, Notification.Type.Info)) }
        }
    }

    /** Opens the window with the downloads. */
    private fun downloads(platform: DesktopPlatform): () -> Unit = {
        platform.openDownloadsRequest.value = true
        show()
    }

    /** While the window is closed: [notices] say that the app is there, and what is downloaded. */
    private suspend fun standFor(platform: DesktopPlatform, notices: Notices): Unit = withContext(Dispatchers.IO) {
        try {
            runCatching { notices.showRunning() }
            platform.downloads.finished.collect { runCatching { notices.showFinished(it) } }
        } finally {
            notices.takeBack()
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

    private fun darken(component: Component) {
        component.background = BACKGROUND
        (component as? Container)?.components?.forEach(::darken)
    }

    /** Runs [work] when the system knows [window], which is just before it is shown. */
    private fun whenThere(window: java.awt.Window, work: () -> Unit) {
        if (window.isDisplayable) return work()
        window.addHierarchyListener(object : HierarchyListener {
            override fun hierarchyChanged(e: HierarchyEvent) {
                if (!window.isDisplayable) return
                window.removeHierarchyListener(this)
                work()
            }
        })
    }

    /** Keeps where the window is. (Not the full screen of a video, and not the size of a maximised window.) */
    private suspend fun keepPlace(state: WindowState, settings: KeyValueStore) {
        var bounds = WindowPlace.read(settings).bounds
        // What the system made of the place it was given (some take a few pixels off each time): not the user's doing.
        var given: Triple<WindowPlacement, WindowPosition, DpSize>? = null
        snapshotFlow { Triple(state.placement, state.position, state.size).takeUnless { state.isMinimized || isCovering || state.placement == WindowPlacement.Fullscreen } }.collectLatest { now ->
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

    /** The window covers the whole screen for now ([Windows.coverScreen]): that is not its place. */
    var isCovering by mutableStateOf(false)

    private val BACKGROUND = Color(0x08, 0x07, 0x06)
    private const val SETTLED_MS = 500L
    private const val SOON_MS = 20_000L
    private const val TOO_MANY = 4
}
