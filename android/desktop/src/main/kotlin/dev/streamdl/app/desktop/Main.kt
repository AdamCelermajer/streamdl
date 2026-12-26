package dev.streamdl.app.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.streamdl.app.desktop.mac.MacApp
import dev.streamdl.app.desktop.player.DesktopPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.StreamDlRoot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Color
import java.awt.Dimension
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (Os.current == Os.MAC) MacApp.setUp()
    val platform = DesktopPlatform.start()
    // A video to play at once: the tests of the player.
    System.getProperty("streamdl.play")?.let { platform.play(PlayRequest(url = it, title = "Test", subtitle = "S01E01 - Test", kind = "movie", metaId = "test", videoId = "test")) }
    application(exitProcessOnExit = false) {
        val state = rememberWindowState(size = DpSize(1280.dp, 800.dp))
        Window(onCloseRequest = ::exitApplication, state = state, title = "StreamDL") {
            LaunchedEffect(Unit) {
                // No white window before the first picture, and none too small for the screens.
                window.background = Color(0x0B, 0x0B, 0x0F)
                window.minimumSize = Dimension(420, 560)
                withFrameNanos { }
                Times.mark("window")
            }
            LaunchedEffect(Unit) {
                platform.playing.filterNotNull().collect { request ->
                    DesktopPlayer.play(request, window, state, until = { platform.playing.first { it !== request } })
                    platform.playing.compareAndSet(request, null)
                }
            }
            val playing by platform.playing.collectAsState()
            AtTheDesk(window, keys = playing == null) { StreamDlRoot(args.firstOrNull()) }
        }
    }
    // A video that was open to the last.
    runBlocking { withTimeoutOrNull(1500) { DesktopPlayer.finish() } }
    exitProcess(0)
}
