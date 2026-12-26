package dev.streamdl.app.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.appScope
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.MenuChoice
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.PlayerMenuContent
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.player.SubtitleStyle
import dev.streamdl.app.player.endTolerance
import dev.streamdl.app.player.openStream
import dev.streamdl.app.player.sanitizeHeaders
import dev.streamdl.app.torrents.releaseTorrent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.Locale

/** One video from opening to closing: its link, its place, and what the account is told. */
internal class Playback(private var request: PlayRequest, private val mpv: Mpv, private val onClose: () -> Unit) {
    private val prefs = PlayerPrefs(Platform.current.settings("player"))
    private var started = false
    private var closed = false
    private var last = MpvState()

    val title get() = request.title
    val subtitle get() = request.subtitle
    var error by mutableStateOf<String?>(null)
        private set
    var speed by mutableStateOf(1f)
        private set
    var style by mutableStateOf(prefs.subtitleStyle)
        private set

    suspend fun open(fromMs: Long? = null) {
        error = null
        try {
            if (request.url.isEmpty()) {
                val playable = CoreProvider.await().openStream(request.stream ?: return fail("This stream could not be played."))
                request = request.copy(url = playable.url, headers = playable.headers)
            }
            if (!playable(request.url)) return fail("This stream could not be played.")
            val start = fromMs ?: withContext(Dispatchers.IO) { CoreProvider.get().resumePosition(request.metaId, request.videoId) }
            if (closed) return
            mpv.setSubtitleScale(style.size.scale)
            mpv.open(request.url, sanitizeHeaders(request.headers), start)
            Times.mark("video asked for")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(if (Platform.current.isOnline()) e.userMessage() else "You are offline.")
        }
    }

    /** Only a file of the app or a web address: mpv can open much else. */
    private fun playable(url: String): Boolean {
        val scheme = runCatching { URI(url).scheme?.lowercase() }.getOrNull()
        return scheme == "http" || scheme == "https" || File(url).let { it.isAbsolute && it.isFile }
    }

    fun onState(state: MpvState) {
        if (closed || error != null) return
        val before = last
        last = state.copy(positionMs = state.positionMs.takeIf { it > 0 } ?: before.positionMs, durationMs = state.durationMs.takeIf { it > 0 } ?: before.durationMs)
        if (state.failed) return fail(if (started) "Playback stopped: the server no longer answers." else "This stream could not be played.")
        if (state.started && !started) {
            started = true
            Times.mark("first picture")
            report(PlaybackEvent.STARTED)
            request.stream?.let { stream -> appScope.launch(Dispatchers.IO) { runCatching { CoreProvider.get().rememberStream(stream) } } }
        }
        if (started && state.paused && !before.paused) report(PlaybackEvent.PAUSED)
        if (state.ended && last.positionMs >= last.durationMs - endTolerance(last.durationMs)) close(PlaybackEvent.ENDED)
    }

    private fun fail(message: String) {
        if (started) report(PlaybackEvent.STOPPED)
        error = message
    }

    suspend fun retry() {
        val at = last.positionMs.takeIf { started && it > 0 }
        try {
            request.stream?.let { stream ->
                val fresh = withContext(Dispatchers.IO) { CoreProvider.get().freshStream(stream) }
                request = request.copy(url = "", headers = emptyMap(), stream = fresh)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e.userMessage())
        }
        open(at)
    }

    fun otherStreams() {
        PlayerLauncher.requestOtherStreams(request)
        close()
    }

    val canRetry get() = request.stream != null

    fun togglePlay() = mpv.setPaused(!last.paused)

    fun seekTo(ms: Long) {
        val end = (last.durationMs - 1000).takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = ms.coerceIn(0, end)
        last = last.copy(positionMs = target)
        mpv.seekTo(target)
    }

    fun seekBy(ms: Long) = seekTo(last.positionMs + ms)

    fun menu(menu: PlayerMenu, state: MpvState): PlayerMenuContent {
        fun of(kind: String) = state.tracks.filter { it.kind == kind }.map { MenuChoice(it.id, it.language?.let(::languageName) ?: it.title ?: "Track ${it.id}", it.title.takeIf { _ -> it.language != null }, it.selected) }
        return when (menu) {
            PlayerMenu.SUBTITLES -> of("sub").let { subs -> PlayerMenuContent(subtitles = listOf(MenuChoice(-1, "Off", null, subs.none { it.selected })) + subs) }
            PlayerMenu.SETTINGS -> PlayerMenuContent(audio = of("audio"), speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f), speed = speed)
        }
    }

    fun chooseSpeed(value: Float) {
        speed = value
        mpv.setSpeed(value)
    }

    fun chooseStyle(value: SubtitleStyle) {
        style = value
        prefs.subtitleStyle = value
        mpv.setSubtitleScale(value.size.scale)
    }

    fun close() = close(PlaybackEvent.STOPPED)

    private fun close(event: PlaybackEvent) {
        if (closed) return
        if (started && error == null) report(event)
        closed = true
        mpv.close()
        releaseTorrent(request.url)
        onClose()
    }

    private fun report(event: PlaybackEvent) {
        val duration = last.durationMs
        // Nothing known yet: a saved place is not overwritten with the beginning.
        if (duration <= 0) return
        val r = request
        val position = if (event == PlaybackEvent.ENDED) duration else last.positionMs.coerceIn(0, duration)
        val report = ProgressReport(r.kind, r.metaId, r.videoId, r.title, r.poster, r.season, r.episode, position, duration, event)
        appScope.launch(oneByOne) { inOrder.withLock { runCatching { CoreProvider.await().reportProgress(report) } } }
    }

    companion object {
        /** One report after the other, in the order they were made. */
        private val oneByOne = Dispatchers.IO.limitedParallelism(1)
        private val inOrder = Mutex()

        /** Returns when all reports made so far were sent. */
        suspend fun reported() = withContext(oneByOne) { inOrder.withLock { } }
    }
}

/** "eng", "pt-BR" in words. */
private fun languageName(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifEmpty { code }
