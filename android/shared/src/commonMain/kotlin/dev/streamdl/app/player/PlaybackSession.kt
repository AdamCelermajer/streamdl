package dev.streamdl.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.isDownloadedFile
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.torrents.StartProgress
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.torrents.askTorrentStatus
import dev.streamdl.app.torrents.isTorrentAddress
import dev.streamdl.app.torrents.releaseTorrent
import dev.streamdl.app.torrents.torrentErrorMessage
import dev.streamdl.app.torrents.torrentStatusText
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.streams.SmartPrefsStore
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a player shows; its [PlaybackSession] writes it on the main thread. */
internal class PlayerUi {
    /** Nothing to see yet, or a live stream is opened anew. */
    var waiting by mutableStateOf(true)

    /** The video has stopped to load more. */
    var buffering by mutableStateOf(false)

    /** Under the spinner: "Connected to 12 people, 2.4 MB/s". */
    var loadingText by mutableStateOf<String?>(null)

    /** The bar with it while [waiting]: how near the first picture is. Null: no bar. */
    var loadingProgress by mutableStateOf<Float?>(null)

    var error by mutableStateOf<String?>(null)
    var canRetry by mutableStateOf(true)
    var controls by mutableStateOf(true)

    /** The video is over, and the next episode or a question about it comes: nothing to control. */
    var over by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var positionMs by mutableStateOf(0L)
    var durationMs by mutableStateOf(0L)
    var menu by mutableStateOf<PlayerMenu?>(null)
    var menuContent by mutableStateOf(PlayerMenuContent())

    var lastTouch by mutableStateOf(0L)

    /** What a finger that slides over the video changes right now. */
    var swipe by mutableStateOf<Swipe?>(null)
}

/** What a [PlaybackSession] asks the core for, and tells it ([CoreSessionSource]). */
internal interface SessionSource {
    suspend fun resumePosition(metaId: String, videoId: String): Long
    suspend fun open(stream: StreamItem): PlayableStream

    /** The same stream with a link of now. */
    suspend fun fresh(stream: StreamItem): StreamItem

    /** [url] is not played any more. */
    fun giveBack(url: String, finished: Boolean)
    fun remember(stream: StreamItem)
    suspend fun savedSubtitles(metaId: String, videoId: String): List<SubtitleTrack>

    /** What the subtitle addons have for [stream]: all that is there, again after each answer. Null: nothing can be asked. */
    fun addonSubtitles(kind: String, videoId: String, stream: StreamItem?): Flow<List<SubtitleTrack>>?

    /** The same, for later. */
    fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?)
    fun report(report: ProgressReport)

    /** What [metaId] turned out to be. */
    fun saw(metaId: String, live: Boolean, sound: Boolean)
    fun isOnline(): Boolean

    /** The app itself fetches [stream]. */
    fun fetches(stream: StreamItem): Boolean
    suspend fun torrentStatus(stream: StreamItem): TorrentStatus?
}

internal object CoreSessionSource : SessionSource {
    override suspend fun resumePosition(metaId: String, videoId: String) = withContext(ioDispatcher) { CoreProvider.get().resumePosition(metaId, videoId) }
    override suspend fun open(stream: StreamItem) = CoreProvider.await().openStream(stream)
    override suspend fun fresh(stream: StreamItem) = withContext(ioDispatcher) { CoreProvider.get().freshStream(stream) }
    override fun giveBack(url: String, finished: Boolean) = releaseTorrent(url, finished)
    override fun remember(stream: StreamItem) {
        // (Not a player's scope: it is noted also when that closes right now.)
        CoroutineScope(SupervisorJob() + ioDispatcher).launch { runCatching { CoreProvider.get().rememberStream(stream) } }
    }

    override suspend fun savedSubtitles(metaId: String, videoId: String) = withContext(ioDispatcher) { CoreProvider.get().savedSubtitles(metaId, videoId) }
    override fun addonSubtitles(kind: String, videoId: String, stream: StreamItem?) = AddonSubtitles.request(kind, videoId, stream)
    override fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?) = AddonSubtitles.prefetch(kind, videoId, stream)
    override fun report(report: ProgressReport) = PlaybackReports.send(report)
    override fun saw(metaId: String, live: Boolean, sound: Boolean) = LiveTitles.shared.saw(metaId, live = live, sound = sound)
    override fun isOnline() = Platform.current.isOnline()
    override fun fetches(stream: StreamItem) = Torrents.gate.fetches(stream)
    override suspend fun torrentStatus(stream: StreamItem) = askTorrentStatus(CoreProvider.await(), stream)
}

/** The device around a player. Main thread only. */
internal interface PlayerHost {
    /** The user's languages as 2-letter codes ("en", "pl"), the most wanted first. */
    fun languages(): List<String>

    /** The languages of the subtitles that go with downloads: the person reads these, too. */
    fun downloadLanguages(): List<String> = emptyList()

    fun fileExists(path: String): Boolean

    /** The player can be seen: a film that gets ready while it cannot does not start. */
    fun onScreen(): Boolean

    /** The screen does not go dark by itself. */
    fun keepScreenOn(on: Boolean)

    /** It plays now: the system shows what it is, and its buttons do what [keys] says. Null: not here. */
    fun nowPlaying(request: PlayRequest, keys: PlayerKeys): NowPlaying? = null

    /** [request] is likely to be played after this one: its server can be asked for its beginning. [cool]: it is not, after all. */
    fun warm(request: PlayRequest) {}
    fun cool() {}
}

/** What the system shows of the video: the lock screen, a headset's buttons. */
internal interface NowPlaying {
    fun show(now: NowPlayingState)
    fun close()
}

/** The system counts on from [positionMs] by itself. */
internal data class NowPlayingState(
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val live: Boolean,
    /** Without a picture. */
    val sound: Boolean,
)

/** What the system asks of the player. */
internal interface PlayerKeys {
    fun play()
    fun pause()
    fun toggle()
    fun seekTo(ms: Long)
    fun seekBy(deltaMs: Long)

    /** A call comes in: nothing else may be heard. */
    fun interrupted()

    /** [goOn]: what was cut off may play again. */
    fun interruptionOver(goOn: Boolean)
}

/**
 * The playback of one request: Android's PlayerActivity rules on a [PlaybackEngine]. [carried]: what
 * was chosen in the episode before. [onOver] is asked at the end: true = the player stays open. Main thread only.
 */
internal class PlaybackSession(
    var request: PlayRequest,
    val engine: PlaybackEngine,
    private val host: PlayerHost,
    private val carried: PlayerChoices,
    private val onChapters: (List<Chapter>) -> Unit,
    val onOver: () -> Boolean,
    val onClose: () -> Unit,
    private val source: SessionSource = CoreSessionSource,
    val prefs: PlayerPrefs = PlayerPrefs(Platform.current.settings("player")),
    private val clock: () -> Long = ::monotonicMillis,
    private val film: FilmFirst = FilmFirst(always = false, clock),
    /** Runs what takes a while, for as long as the player is there. */
    private val launch: (suspend () -> Unit) -> Unit = {},
) {
    val ui = PlayerUi()
    var started = false
        private set
    var ended = false
        private set

    /** [close] ran: the player is going away. */
    var closed = false
        private set
    var failed = false
        private set
    private var remembered = false
    private var resumeChecked = false
    private var resumedAtMs = 0L
    private var resumeKnown = false
    var lastPositionMs = 0L
        private set
    var lastDurationMs = 0L
        private set
    var speed = carried.speed
        private set

    /** Live, or without a picture: other rules. */
    val live = LivePlayback(engine.saysOldState, clock) { live, sound ->
        source.saw(request.metaId, live, sound)
        // Nobody has to look at it.
        if (sound) host.keepScreenOn(false)
    }
    private var nowPlaying: NowPlaying? = null
    private var nowPlayingAsked = false

    /** Counts how often a video was opened here: subtitles that arrive late belong to one of them. */
    private var opening = 0
    val localFile get() = isDownloadedFile(request.url)

    /** Opens the video. Its subtitle files are added afterwards ([attachSubtitles]): it does not wait for them. */
    suspend fun load(startMs: Long?) {
        opening++
        subtitleChosen = false
        shownBefore = null
        ui.error = null
        ui.waiting = true
        failed = false
        if (request.unresolved && !getLink()) return
        // (Only a download is a file: an addon cannot name one on the device.)
        if (if (localFile) request.stream != null else !isWebLink(request.url)) {
            fail(NOT_PLAYED)
            return
        }
        if (localFile && !host.fileExists(request.url)) {
            fail("This file was moved or deleted.", canRetry = false)
            return
        }
        // On their way while the link and the saved position are looked for.
        source.prefetchSubtitles(request.kind, request.videoId, request.stream)
        val refused = engine.refuses(sanitizeHeaders(request.headers))
        if (refused != null) {
            fail(refused, canRetry = false)
            return
        }
        val resumeMs = startMs ?: runCatching { source.resumePosition(request.metaId, request.videoId) }.getOrDefault(0L)
        resumedAtMs = resumeMs.coerceAtLeast(0)
        resumeKnown = true
        if (closed) return
        openLink(resumedAtMs)
        if (speed != 1f) engine.setRate(speed)
        if (subtitleDelayMs != 0) engine.delaySubtitles(subtitleDelayMs)
        if (soundDelayMs != 0) engine.delaySound(soundDelayMs)
    }

    /** The player opened before there was a link ([opensAtOnce]). False: there is none, or the player was closed. */
    private suspend fun getLink(): Boolean {
        val stream = request.stream ?: return false
        try {
            val playable = source.open(stream)
            request = request.copy(url = playable.url, headers = playable.headers)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            fail(if (!source.isOnline()) OFFLINE else t.userMessage())
            return false
        }
        if (closed) giveBack(finished = false)
        return !closed
    }

    private fun openLink(startMs: Long) {
        loaded = LoadedPart(startMs)
        choosingTicks = CHOOSING_TICKS
        engine.open(EngineVideo(request.url, localFile, sanitizeHeaders(request.headers), startMs, prefs.subtitleStyle, subtitle?.language))
    }

    private fun giveBack(finished: Boolean) = source.giveBack(request.url, finished)

    /**
     * Adds the subtitle files of the video that [load] has just opened: those saved with a
     * download or sent with the stream at once, those of each addon when it has answered (the engine takes
     * them while it plays). None is shown by itself: only one in the language of the [subtitle] of the episode before.
     */
    suspend fun attachSubtitles() {
        val mine = opening
        fun gone() = closed || failed || ended || opening != mine
        if (gone()) return
        val saved = savedSubtitles()
        if (gone()) return
        val chosen = shownLanguage()
        val savedFirst = saved.firstOrNull { chosen != null && languageCode(it.lang) == chosen }
        saved.forEach { track -> engine.addSubtitle(track.file(local = true), track === savedFirst) }
        // Those that came with the stream are there already.
        val own = request.stream?.subtitles.orEmpty()
        val ofStream = remoteSubtitles(own, perLanguage = most)
        val ownShown = savedFirst == null && !subtitleChosen && ofStream.any { it.second }
        ofStream.forEach { (track, select) -> engine.addSubtitle(track.file(local = false), select && ownShown) }
        val ofOwn = own.map { it.url }.toSet()
        val added = HashSet<String>()
        var shown = savedFirst != null || ownShown
        source.addonSubtitles(request.kind, request.videoId, request.stream)?.takeWhile { !gone() }?.collect { there ->
            remoteSubtitles(there.filter { it.url !in ofOwn }, perLanguage = if (engine.takesAllSubtitles) SUBTITLES_PER_LANGUAGE else 2).forEach { (track, first) ->
                if (added.size >= most || !added.add(track.url)) return@forEach
                val select = first && !shown && !subtitleChosen
                if (select) shown = true
                engine.addSubtitle(track.file(local = false), select)
            }
        }
    }

    /** The language of the subtitles chosen by hand. Null: none are shown. */
    private fun shownLanguage(): String? = subtitle?.language?.let(::languageCode)

    private val most = if (engine.takesAllSubtitles) MOST_SUBTITLES else MAX_FILES

    private fun SubtitleTrack.file(local: Boolean) = SubtitleFile(url, local, lang, label, addonName)

    /** A line of the subtitle menu was tapped since the video was opened. */
    private var subtitleChosen = false

    /** The subtitle files saved with the download that is played. */
    private suspend fun savedSubtitles(): List<SubtitleTrack> {
        if (!localFile) return emptyList()
        return try {
            source.savedSubtitles(request.metaId, request.videoId)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            emptyList()
        }
    }

    private fun favorites(): List<String> = favoriteLanguages(host.downloadLanguages(), host.languages())

    /**
     * The subtitle files that came with the stream or from the subtitle addons, as on
     * Android: at most [perLanguage] of an addon in a language and [most] in all, the [favorites]
     * first; the first file in the [shownLanguage] is to be shown at once.
     */
    private fun remoteSubtitles(tracks: List<SubtitleTrack>, perLanguage: Int): List<Pair<SubtitleTrack, Boolean>> {
        val chosen = shownLanguage()
        val preferred = favorites().map(::languageCode)
        val counts = HashMap<Pair<String, String>, Int>()
        val seen = HashSet<String>()
        val kept = tracks.filter { t ->
            if (!isWebLink(t.url) || !seen.add(t.url)) return@filter false
            val of = t.addonName to languageCode(t.lang)
            val n = counts[of] ?: 0
            counts[of] = n + 1
            n < perLanguage
        }.sortedBy { t -> preferred.indexOf(languageCode(t.lang)).let { if (it < 0) Int.MAX_VALUE else it } }.take(most)
        var selected = false
        return kept.map { t ->
            val select = !selected && chosen != null && languageCode(t.lang) == chosen
            if (select) selected = true
            t to select
        }
    }

    /** Called about 4 times a second. */
    fun tick() {
        if (failed || ended || closed) return
        // (First: the clip's place and length are not the video's.)
        if (isPlaceholder()) return
        val state = engine.state()
        val position = engine.positionMs()
        val duration = engine.durationMs()
        if (duration > 0) lastDurationMs = duration
        if (position > 0) lastPositionMs = position
        ui.positionMs = lastPositionMs
        ui.durationMs = lastDurationMs
        val playing = engine.isPlaying()
        ui.playing = playing
        ui.buffering = engine.waitsForMore()
        film.look(playing && !live.sound, ui.buffering)
        if (playing) live.playing(request.kind, lastDurationMs, hasPicture = { pictureOff || engine.hasPicture() })
        // It got ready after the app was left: it does not play where nobody sees it.
        if (playing && ui.waiting && Kinds.isFilm(request.kind) && !host.onScreen()) engine.pause()
        if (live.opensNow()) {
            engine.stop()
            openLink(0)
            return
        }
        if (live.isStuck(ui.buffering)) {
            reopensLive()
            return
        }
        // MobileVLCKit 3's state is the last event it saw: a video that plays often reads
        // "ES added" or "buffering", and the end of a file often reads "stopped", not "ended"
        // (seen on CI: the spinner stayed up over a playing video). So what the player does
        // counts too: playing is playing, and stopped at the end of a video that was playing is
        // its end. A "stopped" elsewhere (a video opened again) is left alone.
        stoppedTicks = if (state == EngineState.STOPPED && !playing) stoppedTicks + 1 else 0
        when (state) {
            EngineState.ENDED -> onEnded()
            EngineState.ERROR -> onError()
            EngineState.PAUSED -> ui.waiting = live.reconnecting
            EngineState.STOPPED -> if (started && (stoppedTicks >= 2 && atTheEnd() || stoppedTicks >= 8 && live.live)) onEnded()
            else -> if (state == EngineState.PLAYING || playing) onPlaying()
        }
        if (started && !failed && !ended && !closed) tellSystem(playing && !ui.waiting)
        if (playing || state == EngineState.PAUSED) {
            if (shownBefore != null) showAsBefore()
            if (started && choosingTicks > 0) chooseAsBefore()
        }
        if (started && chapterTicks > 0) lookForChapters()
    }

    /** What the link of now gives has played: it is the video. */
    private var played = false

    /**
     * An addon's clip ("your file is being downloaded") in the place of the video. Played, its end
     * would count as the end of the film: a message is shown instead, and nothing is reported.
     */
    private fun isPlaceholder(): Boolean {
        val stream = request.stream ?: return false
        // (A torrent's own file is none, however small: its addon may have named the size of the whole torrent.)
        if (played || isTorrentAddress(request.url)) return false
        val size = engine.fileSize() ?: return false
        val path = request.url.substringBefore('?').substringBefore('#')
        if (isManifest(path, null) || !isPlaceholderClip(path.substringAfterLast('/'), size, stream.sizeBytes)) return false
        fail("The video is not ready yet. Try again in a few minutes.")
        return true
    }

    /** The engine knows the chapters soon after it has opened the file: they are asked for during the first 5 s. */
    private var chapterTicks = 20

    private fun lookForChapters() {
        chapterTicks--
        val found = engine.chapters()
        if (found.isEmpty()) return
        chapterTicks = 0
        onChapters(found)
    }

    /** The tracks chosen by hand, in this episode or the one before. */
    private var audio = carried.audio
    private var subtitle = carried.subtitle

    /** One without a language was chosen in this video: that says nothing about the next one. */
    private var nameless = false

    /** How often the tracks of the video that has just been opened are still looked through: the engine finds them one after the other. */
    private var choosingTicks = 0

    private fun chooseAsBefore() {
        choosingTicks--
        audio?.let { wanted ->
            val tracks = engine.audioTracks().filter { it.id >= 0 }
            val choices = tracks.map { it.choice }
            // Another one in its language only when the very same one does not turn up.
            val at = sameTrack(wanted, choices) ?: if (choosingTicks == 0) similarTrack(wanted, choices) else null
            at?.let { tracks[it].id }?.takeIf { it != engine.currentAudio() }?.let(engine::selectAudio)
        }
        if (subtitleChosen) return
        val wanted = subtitle
        if (wanted == null) {
            // Nobody has asked for the track that a file shows by itself.
            if (!nameless && engine.currentSubtitle() >= 0) engine.selectSubtitle(-1)
            return
        }
        val tracks = engine.subtitleTracks()
        val at = sameTrack(wanted, tracks.map { it.choice })
        if (at != null) {
            subtitleChosen = true
            engine.selectSubtitle(tracks[at].id)
        } else if (choosingTicks == 0) {
            // Another one in its language, but none in another language.
            val same = tracks.filter { it.choice.language?.let(::languageCode) == shownLanguage() }
            if (same.none { it.id == engine.currentSubtitle() }) engine.selectSubtitle(subtitleGroups(same, emptyList()).firstOrNull()?.usual?.id ?: -1)
        }
    }

    fun choices() = PlayerChoices(speed, audio, subtitle)

    private var stoppedTicks = 0

    private fun atTheEnd(): Boolean =
        lastDurationMs > 0 && lastPositionMs > 0 && lastPositionMs >= lastDurationMs - endTolerance(lastDurationMs)

    private fun onPlaying() {
        if (restartIfResumedAtTheEnd()) return
        ui.waiting = false
        played = true
        if (!started) {
            started = true
            report(PlaybackEvent.STARTED)
        }
        // (Not what is live: without a length that takes a few seconds to know.)
        if (!remembered && !live.live && (lastDurationMs > 0 || live.decided)) {
            remembered = true
            request.stream?.let(source::remember)
        }
    }

    /** The saved position is past the end of this file (another cut): start at the beginning. */
    private fun restartIfResumedAtTheEnd(): Boolean {
        if (resumeChecked || lastDurationMs <= 0) return false
        resumeChecked = true
        if (resumedAtMs <= 0 || resumedAtMs < lastDurationMs - endTolerance(lastDurationMs)) return false
        engine.seekTo(0)
        return true
    }

    private fun onEnded() {
        if (reopensLive()) return
        if (!started) {
            fail(NOT_PLAYED)
            return
        }
        val reachedEnd = if (lastDurationMs > 0) atTheEnd() else lastPositionMs >= 60_000
        if (reachedEnd) {
            over()
        } else {
            fail(if (isTorrentAddress(request.url)) torrentErrorMessage(started = true) else "Playback stopped before the end.")
        }
    }

    /** The app leaves the screen, where the film does not play on: the downloads need not wait for it. */
    fun letDownloadsGoOn() = film.end()

    private fun over() {
        ended = true
        film.end()
        report(PlaybackEvent.ENDED)
        tellSystem(playing = false)
        ui.playing = false
        ui.menu = null
        ui.over = true
        // A question nobody answers does not keep the screen on.
        host.keepScreenOn(false)
        if (!onOver()) close(reportStop = false)
    }

    /** A live stream has no end: it broke off, and is opened anew for a while. True: dealt with. */
    private fun reopensLive(): Boolean {
        if (!live.live) return false
        if (live.brokeOff()) ui.waiting = live.reconnecting else fail(LIVE_LOST)
        return true
    }

    private fun onError() {
        if (reopensLive()) return
        if (started && failedAtTheEnd(lastPositionMs, lastDurationMs)) {
            over()
            return
        }
        fail(
            if (!source.isOnline() && !localFile) {
                OFFLINE
            } else if (isTorrentAddress(request.url)) {
                torrentErrorMessage(started)
            } else if (started) {
                "Playback stopped: the server no longer answers."
            } else {
                NOT_PLAYED
            },
        )
    }

    fun fail(message: String, canRetry: Boolean = !localFile) {
        if (failed) return
        failed = true
        film.end()
        if (leadsToStreams(canRetry)) return
        if (started) report(PlaybackEvent.STOPPED)
        engine.pause()
        tellSystem(playing = false)
        ui.waiting = false
        ui.canRetry = canRetry
        ui.error = message
    }

    /** A fresh link was asked for without a word ([PlayRequest.orStreams]). */
    private var renewed = false

    /** [PlayRequest.orStreams]: a web link can only be too old, so a fresh one is tried once; then it is the title's page. */
    private fun leadsToStreams(canRetry: Boolean): Boolean {
        if (!request.orStreams || started || !source.isOnline()) return false
        if (canRetry && !renewed && request.stream != null && isWebLink(request.url) && !isTorrentAddress(request.url)) {
            renewed = true
            ui.waiting = true
            launch(::retry)
        } else {
            otherStreams()
        }
        return true
    }

    /** "Try again": a fresh link for the stream (the old one can have expired), from where it stopped. */
    suspend fun retry() {
        live.reset()
        val startMs = lastPositionMs.takeIf { started && it > 0 }
        ui.error = null
        ui.waiting = true
        val stream = request.stream
        if (stream != null) {
            try {
                val fresh = source.fresh(stream)
                val playable = source.open(fresh)
                if (closed) {
                    source.giveBack(playable.url, finished = false)
                    return
                }
                if (playable.url != request.url) giveBack(finished = false)
                request = request.copy(url = playable.url, headers = playable.headers, stream = fresh)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (closed || leadsToStreams(canRetry = false)) return
                ui.waiting = false
                ui.error = when {
                    !source.isOnline() -> OFFLINE
                    t is CoreException -> t.userMessage()
                    else -> "The stream could not be opened again."
                }
                return
            }
        }
        engine.stop()
        started = startMs != null
        played = false
        resumeChecked = startMs != null
        load(startMs)
        attachSubtitles()
    }

    fun togglePlay() {
        cutOff = false
        if (engine.isPlaying()) {
            engine.pause()
            live.paused()
            if (started) tellSystem(playing = false)
            if (started) report(PlaybackEvent.PAUSED)
        } else {
            if (started) tellSystem(playing = true)
            if (live.resumesAnew()) ui.waiting = true else engine.play()
        }
    }

    // ---- The lock screen, a headset, a call --------------------------------------------------

    private var told: NowPlayingState? = null
    private var toldAt = 0L

    /** Only what is news: the system counts the time by itself. */
    private fun tellSystem(playing: Boolean) {
        if (!nowPlayingAsked) {
            nowPlayingAsked = true
            nowPlaying = host.nowPlaying(request, keys)
        }
        val system = nowPlaying ?: return
        val now = clock()
        val state = NowPlayingState(playing, lastPositionMs, lastDurationMs, speed, live.live, live.sound)
        told?.let { before ->
            val expected = before.positionMs + if (before.playing) ((now - toldAt) * before.speed).toLong() else 0L
            if (state.copy(positionMs = before.positionMs) == before && abs(state.positionMs - expected) < TOLD_AGAIN_MS) return
        }
        told = state
        toldAt = now
        system.show(state)
    }

    /** The app is not on the screen, and the film was asked to go on there: only its sound does. */
    private var pictureOff = false

    /** The app is back on the screen. */
    fun seenAgain() {
        if (!pictureOff) return
        pictureOff = false
        engine.showPicture(true)
        // (Else there is none before the next whole picture of the film.)
        if (!failed && !ended && !closed) seekTo(lastPositionMs)
    }

    /** An interruption paused it, nobody else. */
    private var cutOff = false

    private val keys = object : PlayerKeys {
        private val over get() = failed || ended || closed

        override fun play() {
            if (over || engine.isPlaying()) return
            if (!live.sound && !host.onScreen()) {
                // (A live stream may have to be opened anew, which is not done without a picture.)
                if (live.live) return
                if (!pictureOff) engine.showPicture(false)
                pictureOff = true
            }
            togglePlay()
        }

        override fun pause() {
            if (!over && engine.isPlaying()) togglePlay()
        }

        override fun toggle() = if (engine.isPlaying()) pause() else play()

        override fun seekTo(ms: Long) {
            if (!over && lastDurationMs > 0) this@PlaybackSession.seekTo(ms.coerceIn(0, (lastDurationMs - 1000).coerceAtLeast(0)))
        }

        override fun seekBy(deltaMs: Long) {
            if (!over && lastDurationMs > 0) this@PlaybackSession.seekBy(deltaMs)
        }

        override fun interrupted() {
            if (over || !engine.isPlaying()) return
            togglePlay()
            cutOff = true
        }

        override fun interruptionOver(goOn: Boolean) {
            if (cutOff && goOn && (live.sound || host.onScreen())) play()
            cutOff = false
        }
    }

    /** The place counts at once, also while it is paused: closing now keeps it. */
    fun seekTo(ms: Long) {
        val target = ms.coerceAtLeast(0)
        engine.seekTo(target)
        film.jumped()
        lastPositionMs = target
        ui.positionMs = target
        loaded.jumped(target, torrent)
    }

    fun seekBy(deltaMs: Long) {
        val target = (engine.positionMs() + deltaMs).coerceAtLeast(0)
        seekTo(if (lastDurationMs > 0) target.coerceAtMost(lastDurationMs - 1000) else target)
    }

    fun menuContent(menu: PlayerMenu): PlayerMenuContent = when (menu) {
        PlayerMenu.SUBTITLES -> {
            val current = engine.currentSubtitle()
            val tracks = engine.subtitleTracks()
            PlayerMenuContent(
                languages = subtitleGroups(tracks, favorites()).byNativeName(), subtitle = current,
            )
        }
        PlayerMenu.AUDIO -> {
            val tracks = engine.audioTracks().filter { it.id >= 0 }.map { SoundTrack(it.id, it.info?.language, if (it.info != null) it.info.label else it.name, it.channels, it.format) }
            PlayerMenuContent(audio = soundLines(tracks, engine.currentAudio()))
        }
        PlayerMenu.SETTINGS -> {
            val current = engine.currentAudio()
            PlayerMenuContent(
                audio = engine.audioTracks().filter { it.id >= 0 }.map { MenuChoice(it.id, it.name, it.detail, it.id == current) },
                speeds = SPEEDS,
                speed = speed,
            )
        }
    }

    /** For a menu that has the languages apart from their tracks. */
    fun subtitleGroups(): List<SubtitleGroup> = subtitleGroups(engine.subtitleTracks(), favorites())

    fun chooseAudio(id: Int) {
        choosingTicks = 0
        engine.selectAudio(id)
        audio = engine.audioTracks().firstOrNull { it.id == id }?.choice
    }

    fun chooseSubtitle(id: Int) {
        subtitleChosen = true
        engine.selectSubtitle(id)
        // An addon's file is just "Track 3" to VLC: that says nothing about the next episode.
        subtitle = engine.subtitleTracks().firstOrNull { it.id == id }?.choice?.takeIf { it.language != null }
        nameless = id >= 0 && subtitle == null
    }

    fun chooseSpeed(value: Float) {
        speed = value
        engine.setRate(value)
    }

    /** Of this video: another one has files of its own. */
    var subtitleDelayMs = 0
        private set

    fun delaySubtitles(ms: Int) {
        subtitleDelayMs = ms
        engine.delaySubtitles(ms)
    }

    /** Of this video, as well. */
    var soundDelayMs = 0
        private set

    fun delaySound(ms: Int) {
        soundDelayMs = ms
        engine.delaySound(ms)
    }

    /** A new subtitle style. VLC takes it when the video is opened, so it is opened again there. */
    suspend fun setSubtitleStyle(style: SubtitleStyle) {
        if (style == prefs.subtitleStyle) return
        prefs.subtitleStyle = style
        if (engine.setSubtitleStyle(style) || failed || !started) return
        val at = engine.positionMs()
        val wasPlaying = engine.isPlaying()
        // (Asked for again before it is back from the last time: what was shown then.)
        val shown = shownBefore ?: Shown(engine.currentAudio(), engine.currentSubtitle())
        engine.stop()
        resumeChecked = true
        load(at)
        shownBefore = shown
        choosingTicks = 0
        if (!wasPlaying) engine.pause()
        attachSubtitles()
    }

    /** The tracks of a video that was opened again: it has the same ones, with the same ids. */
    private class Shown(val audio: Int, val subtitle: Int)

    private var shownBefore: Shown? = null

    private fun showAsBefore() {
        val shown = shownBefore ?: return
        if (engine.audioTracks().none { it.id == shown.audio } && shown.audio >= 0) return
        shownBefore = null
        if (engine.currentAudio() != shown.audio) engine.selectAudio(shown.audio)
        if (engine.currentSubtitle() != shown.subtitle) engine.selectSubtitle(shown.subtitle)
    }

    // ---- A torrent the app fetches itself ----------------------------------------------------

    private var torrent: TorrentStatus? = null
    private var loaded = LoadedPart(0)

    /**
     * Says how a torrent goes while the video waits for it, and how much of it is there while the
     * seek bar is on screen ([shown]). Returns at once for anything else.
     */
    suspend fun followTorrent(shown: () -> Boolean) {
        val stream = request.stream?.takeIf { isTorrentAddress(request.url) || request.unresolved && source.fetches(it) } ?: return
        val progress = StartProgress()
        while (!closed && !ended) {
            val waits = (ui.waiting || ui.buffering) && !failed
            if (waits || shown()) torrent = source.torrentStatus(stream)
            if (resumeKnown) progress.resumes = resumedAtMs > 0
            ui.loadingText = if (waits) torrentStatusText(torrent) else null
            ui.loadingProgress = if (ui.waiting && !failed) progress.next(torrent) else null
            // (Often while the seek bar is there: after a jump the last answer counts from the old place.)
            delay(if (shown()) 250L else 1_000L)
        }
    }

    /** How far the video is loaded, of what the engine has in memory ([bufferedMs]) and what lies on the device beyond it. */
    fun loadedUntil(bufferedMs: Long): Long = loaded.until(bufferedMs, lastDurationMs, torrent)

    // ------------------------------------------------------------------------------------------

    fun report(event: PlaybackEvent) {
        val r = request
        if (lastDurationMs <= 0) return // nothing known yet: a saved position is not overwritten with 0
        source.report(
            ProgressReport(
                kind = r.kind,
                metaId = r.metaId,
                videoId = r.videoId,
                name = r.title,
                poster = r.poster,
                season = r.season,
                episode = r.episode,
                positionMs = if (event == PlaybackEvent.ENDED) lastDurationMs else lastPositionMs.coerceIn(0, lastDurationMs),
                durationMs = lastDurationMs,
                event = event,
            ),
        )
    }

    fun close(reportStop: Boolean = true) {
        if (closed) return
        closed = true
        nowPlaying?.close()
        if (reportStop && started && !ended && !failed) report(PlaybackEvent.STOPPED)
        film.end()
        engine.dispose()
        giveBack(finished = ended)
        onClose()
    }

    /** The next episode takes over: as [close], but the player stays. [finished]: near enough to the end to be watched. */
    fun leave(finished: Boolean) {
        if (closed) return
        closed = true
        nowPlaying?.close()
        if (started && !ended && !failed) report(if (finished) PlaybackEvent.ENDED else PlaybackEvent.STOPPED)
        film.end()
        engine.dispose()
        giveBack(finished = ended || finished)
    }

    fun otherStreams() {
        PlayerLauncher.requestOtherStreams(request)
        close()
    }

    companion object {
        const val OFFLINE = "You are offline."
        const val NOT_PLAYED = "This stream could not be played."
        private const val MAX_FILES = 12
        private const val TOLD_AGAIN_MS = 2_000L

        /** 3 s. */
        private const val CHOOSING_TICKS = 12
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}

/** At most so many files of an addon are offered in one language, and so many in all. (Each is loaded only when it is shown.) */
const val SUBTITLES_PER_LANGUAGE = 30
const val MOST_SUBTITLES = 1000

/** The languages chosen for the subtitles of [downloads]. None, if nobody has chosen: English is only what they begin with. */
private fun chosenLanguages(downloads: List<String>): List<String> = if (downloads == SmartPrefs().subtitles) emptyList() else downloads

/** The languages that stand on top of the subtitle menu: those of the [downloads]. If nobody has chosen any: those of the [device], and English. */
fun favoriteLanguages(downloads: List<String>, device: List<String>): List<String> = chosenLanguages(downloads).ifEmpty { device + "en" }

/** [PlayerHost.downloadLanguages] as they are set. */
fun downloadLanguages(): List<String> = SmartPrefsStore(Platform.current.settings("downloads")).load().subtitles

fun isWebLink(url: String): Boolean = url.substringBefore(':', "").lowercase().let { it == "http" || it == "https" }
