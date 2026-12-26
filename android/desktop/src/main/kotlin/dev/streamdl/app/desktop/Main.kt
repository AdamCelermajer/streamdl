package dev.streamdl.app.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.streamdl.app.desktop.player.PlayerPane
import dev.streamdl.app.desktop.player.Playback
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.StreamDlRoot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Color
import java.awt.Dimension
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (Check.wanted) Check.libraries()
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
                JarDates.repair()
            }
            val playing by platform.playing.collectAsState()
            Box(Modifier.fillMaxSize()) {
                val page = Check.page(::exitApplication) ?: args.firstOrNull()
                key(page) { StreamDlRoot(page) }
                playing?.let { request -> key(request) { PlayerPane(request, window, state, onClose = { platform.playing.compareAndSet(request, null) }) } }
            }
        }
    }
    // The place in a video that was open to the last.
    runBlocking { withTimeoutOrNull(1500) { Playback.reported() } }
    exitProcess(0)
}
