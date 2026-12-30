package dev.streamdl.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.platform.monotonicMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What plays in one open player: an episode and those after it ([NextUp] says which and when).
 * Each has an engine of its own ([engines] makes them): VLC says "ended" of the last video until
 * the next one plays. Main thread only.
 */
internal class PlayerEpisodes(
    request: PlayRequest,
    private val engines: () -> PlaybackEngine,
    private val host: PlayerHost,
    private val scope: CoroutineScope,
    private val onClose: () -> Unit,
    /** The next episode has taken over: it is to be loaded. (A screen that follows [session] may not be there.) */
    private val onNext: (PlaybackSession) -> Unit = {},
) : NextUpPlayer {
    val nextUp: NextUp = NextUp(scope, CoreNextUpSource, this, autoplay = { session.prefs.autoplayNext })
    val skipIntro = SkipIntro()
    var session by mutableStateOf(open(request, CarriedChoices.of(request.metaId, request.videoId), follows = false))
        private set

    /** When the place in the video was reported last. */
    private var reportedAt = 0L

    private fun open(request: PlayRequest, choices: PlayerChoices, follows: Boolean) =
        PlaybackSession(request, engines(), host, choices, follows, ::onChapters, onOver = { nextUp.onEnded() }, onClose = ::closed, launch = { work -> scope.launch { work() } })

    private fun onChapters(chapters: List<Chapter>) {
        nextUp.onChapters(chapters)
        skipIntro.onChapters(chapters)
    }

    private fun closed() {
        nextUp.stop()
        onClose()
    }

    /** Called about 4 times a second. */
    fun tick() {
        val session = session
        session.tick()
        if (!session.started || session.failed || session.ended || session.closed) return
        if (!session.live.live) skipIntro.onPosition(session.lastPositionMs, session.lastDurationMs)
        nextUp.onPosition(session.lastPositionMs, session.lastDurationMs, session.speed, session.engine.isLoaded())
        val now = monotonicMillis()
        // (The next episode can have taken over just now.)
        if (!session.closed && session.engine.isPlaying() && now - reportedAt >= 10_000) {
            reportedAt = now
            session.report(PlaybackEvent.PROGRESS)
        }
    }

    override fun playNext(request: PlayRequest, finished: Boolean) {
        val before = session
        if (before.closed) return
        before.leave(finished)
        host.keepScreenOn(true)
        skipIntro.reset()
        reportedAt = 0
        session = open(request, before.choices(), follows = true)
        onNext(session)
        nextUp.start(request)
    }

    override fun chooseNext(request: PlayRequest, finished: Boolean) {
        val before = session
        if (before.closed) return
        before.leave(finished)
        CarriedChoices.keepFor(request.metaId, request.videoId, before.choices())
        PlayerLauncher.requestOtherStreams(request)
        closed()
    }

    override fun closePlayer() = session.close()

    override fun warm(request: PlayRequest) = host.warm(request)
    override fun cool() = host.cool()
}
