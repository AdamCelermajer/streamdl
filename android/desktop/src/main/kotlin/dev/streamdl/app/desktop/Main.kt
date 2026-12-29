package dev.streamdl.app.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowState
import dev.streamdl.app.desktop.mac.MacApp
import dev.streamdl.app.desktop.player.DesktopPlayer
import dev.streamdl.app.desktop.player.linux.VideoDriver
import dev.streamdl.app.desktop.player.linux.VideoTrial
import dev.streamdl.app.desktop.player.loadPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.StreamDlRoot
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.desk.NoticeBar
import dev.streamdl.app.ui.desk.UpdateBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Dimension
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** [args]: a `stremio://` link the browser hands over, or (tests) the page to start on. */
fun main(args: Array<String>) {
    if (args.firstOrNull() == VideoTrial.WORD) exitProcess(VideoTrial.run())
    if (Check.wanted) Check.libraries()
    if (Os.current == Os.MAC) MacApp.setUp(AppWindow::quit)
    CrashLog.install()
    Look.setUp()
    val argument = args.firstOrNull()
    val link = argument?.takeIf(::isAppLink)
    val one = OneInstance(Folders.data)
    if (argument == OneInstance.QUIT) {
        one.endOther()
        exitProcess(0)
    }
    val first = one.claim(link) { other ->
        if (other == OneInstance.QUIT) return@claim AppWindow.quit()
        other?.takeIf(::isAppLink)?.let(AppLinks::open)
        AppWindow.show()
    }
    if (!first) exitProcess(0)

    val platform = DesktopPlatform.start()
    link?.let(AppLinks::open)
    if (Os.current == Os.MAC) Mac.listen(onLink = { if (isAppLink(it)) AppLinks.open(it) }, onShow = AppWindow::show)
    // Videos to play at once, each when the one before was closed ("a.mkv|b.mkv"): the tests of the player.
    System.getProperty("streamdl.play")?.let { videos ->
        appScope.launch {
            videos.split('|').forEachIndexed { i, url ->
                platform.playing.first { it == null }
                platform.play(PlayRequest(url = url, title = "Test", subtitle = "S01E01 - Test", kind = "movie", metaId = "test", videoId = "test$i"))
            }
        }
    }

    val end = Ending {
        one.close()
        // The place in a video that was open to the last.
        runBlocking { withTimeoutOrNull(1500) { DesktopPlayer.finish() } }
        platform.closeCore()
        Times.mark("ended")
    }
    // Also when the user signs out, or the system ends the app.
    Runtime.getRuntime().addShutdownHook(thread(start = false) { end.once() })
    AppWindow.run(platform) { state -> Content(platform, state, argument.takeIf { link == null }) }
    // Whatever may hang now: no process stays behind without a window.
    thread(isDaemon = true) {
        Thread.sleep(10_000)
        Runtime.getRuntime().halt(1)
    }
    end.once()
    exitProcess(0)
}

@Composable
private fun FrameWindowScope.Content(platform: DesktopPlatform, state: WindowState, page: String?) {
    LaunchedEffect(Unit) {
        // None too small for the screens.
        window.minimumSize = Dimension(WindowPlace.MIN_WIDTH, WindowPlace.MIN_HEIGHT)
        withFrameNanos { }
        Times.mark("window")
        JarDates.repair()
        platform.updates?.begin(platform.observeOnline())
        delay(3000)
        withContext(Dispatchers.IO) {
            loadPlayer()
            if (Os.current == Os.LINUX) VideoDriver.tryOut()
        }
    }
    val fullScreen = remember(window) { FullScreen(state, window) }
    LaunchedEffect(Unit) {
        platform.playing.filterNotNull().collect { request ->
            DesktopPlayer.play(request, window, fullScreen, until = { platform.playing.first { it !== request } })
            platform.playing.compareAndSet(request, null)
        }
    }
    val playing by platform.playing.collectAsState()
    val shown = Check.page(AppWindow::quit) ?: page
    key(shown) { AtTheDesk(window, keys = playing == null, fullScreen) {
        Column {
            Box(Modifier.weight(1f)) { StreamDlRoot(shown) }
            if (playing == null) platform.updates?.let { UpdateBar(it) }
            val noKey by StorageKey.isMissing.collectAsState()
            if (noKey && playing == null) NoticeBar("No keyring could be opened, so you stay signed in only until StreamDL is closed.") { StorageKey.isMissing.value = false }
        }
    } }
}

/** The only links the app takes. (They are never logged: an addon's address can hold the user's keys.) */
internal fun isAppLink(text: String): Boolean = text.startsWith("stremio:", ignoreCase = true)

/** What is done once at the end, however it comes. Whoever asks second waits for it. */
private class Ending(private val work: () -> Unit) {
    private var done = false

    @Synchronized
    fun once() {
        if (done) return
        done = true
        runCatching(work).onFailure { CrashLog.write("ending", it) }
    }
}
