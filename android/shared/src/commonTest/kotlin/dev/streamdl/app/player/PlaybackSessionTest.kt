package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.Playing
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.platform.KeyValueStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MIN = 60_000L
private const val LINK = "https://a.example/film.mkv"
private const val TORRENT_LINK = "http://127.0.0.1:4711/0123456789abcdef0123456789abcdef/1/video.mkv"

/** The rules of the player ([PlaybackSession]) on an engine, a core and a clock of its own. */
class PlaybackSessionTest {
    private class Engine(override val saysOldState: Boolean = false) : PlaybackEngine {
        val opened = ArrayList<EngineVideo>()
        val subtitles = ArrayList<Pair<SubtitleFile, Boolean>>()
        var position = 0L
        var duration = 0L
        var now = EngineState.OPENING
        var playing = false
        var picture = true
        var starved = false
        var size: Long? = null
        var speed = 1f
        var audio: List<PlayerTrack> = emptyList()
        var texts: List<PlayerTrack> = emptyList()
        var audioId = 1
        var textId = -1
        var stops = 0
        var disposed = 0
        var takesStyle = true
        var refusal: String? = null
        var found: List<Chapter> = emptyList()

        override fun refuses(headers: List<Pair<String, String>>) = refusal
        override fun open(video: EngineVideo) {
            opened += video
            position = 0
            now = EngineState.OPENING
            playing = false
        }

        /** It got ready. */
        fun plays(durationMs: Long, atMs: Long = opened.last().startMs) {
            duration = durationMs
            position = atMs
            now = EngineState.PLAYING
            playing = true
        }

        fun says(state: EngineState) {
            now = state
            playing = false
        }

        override var takesAllSubtitles = false
        override fun addSubtitle(file: SubtitleFile, select: Boolean) {
            subtitles += file to select
        }

        override fun play() {
            playing = true
            now = EngineState.PLAYING
        }

        override fun pause() {
            playing = false
            now = EngineState.PAUSED
        }

        override fun stop() {
            stops++
        }

        override fun dispose() {
            disposed++
        }

        override fun seekTo(ms: Long) {
            position = ms
        }

        override fun positionMs() = position
        override fun durationMs() = duration
        override fun state() = now
        override fun isPlaying() = playing
        override fun waitsForMore() = starved
        override fun hasPicture() = picture
        val pictures = ArrayList<Boolean>()
        override fun showPicture(on: Boolean) {
            pictures += on
        }
        override fun setRate(rate: Float) {
            speed = rate
        }

        override fun audioTracks() = audio
        override fun currentAudio() = audioId
        override fun selectAudio(id: Int) {
            audioId = id
        }

        override fun subtitleTracks() = texts
        override fun currentSubtitle() = textId
        override fun selectSubtitle(id: Int) {
            textId = id
        }

        override fun setSubtitleStyle(style: SubtitleStyle) = takesStyle
        override fun chapters() = found
        override fun fileSize() = size
    }

    private class Source : SessionSource {
        var resume = 0L
        var online = true
        var link: suspend (StreamItem) -> PlayableStream = { PlayableStream(LINK, it.headers) }
        var fresh: suspend (StreamItem) -> StreamItem = { it.copy(id = "fresh") }
        var saved: List<SubtitleTrack> = emptyList()
        var addons: Flow<List<SubtitleTrack>>? = emptyFlow()
        val reports = ArrayList<ProgressReport>()
        val events get() = reports.map { it.event }
        val remembered = ArrayList<StreamItem>()
        val givenBack = ArrayList<Pair<String, Boolean>>()
        val seen = ArrayList<Pair<Boolean, Boolean>>()

        override suspend fun resumePosition(metaId: String, videoId: String) = resume
        override suspend fun open(stream: StreamItem) = link(stream)
        override suspend fun fresh(stream: StreamItem) = this.fresh.invoke(stream)
        override fun giveBack(url: String, finished: Boolean) {
            givenBack += url to finished
        }

        override fun remember(stream: StreamItem) {
            remembered += stream
        }

        override suspend fun savedSubtitles(metaId: String, videoId: String) = saved
        override fun addonSubtitles(kind: String, videoId: String, stream: StreamItem?) = addons
        override fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?) = Unit
        override fun report(report: ProgressReport) {
            reports += report
        }

        override fun saw(metaId: String, live: Boolean, sound: Boolean) {
            seen += live to sound
        }

        override fun isOnline() = online
        override fun fetches(stream: StreamItem) = stream.source is StreamSource.Torrent
        override suspend fun torrentStatus(stream: StreamItem): TorrentStatus? = null
    }

    private class Host : PlayerHost {
        var files = setOf<String>()
        var seen = true
        var awake = true
        var forDownloads = listOf("en")
        override fun languages() = listOf("pl", "de")
        override fun downloadLanguages() = forDownloads
        override fun fileExists(path: String) = path in files
        override fun onScreen() = seen
        override fun keepScreenOn(on: Boolean) {
            awake = on
        }

        /** What the system was told, and its buttons. */
        val told = ArrayList<NowPlayingState>()
        var keys: PlayerKeys? = null
        var gone = false
        override fun nowPlaying(request: PlayRequest, keys: PlayerKeys): NowPlaying {
            this.keys = keys
            return object : NowPlaying {
                override fun show(now: NowPlayingState) {
                    told += now
                }

                override fun close() {
                    gone = true
                }
            }
        }
    }

    private class Store : KeyValueStore {
        val values = HashMap<String, String?>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String?) {
            values[key] = value
        }

        override fun getBoolean(key: String, default: Boolean) = values[key]?.toBoolean() ?: default
        override fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
    }

    private fun stream(size: Long? = null, subtitles: List<SubtitleTrack> = emptyList(), source: StreamSource = StreamSource.Url(LINK)) = StreamItem(
        id = "s", name = null, description = null, source = source, filename = null, sizeBytes = size, headers = emptyMap(), bingeGroup = null,
        addonUrl = "https://a.example/manifest.json", addonName = "A", kind = "movie", metaId = "m", videoId = "v", playable = true, downloadable = true,
        subtitles = subtitles,
    )

    private fun request(url: String = LINK, stream: StreamItem? = stream(), kind: String = "movie", headers: Map<String, String> = emptyMap()) =
        PlayRequest(url = url, headers = headers, title = "Film", kind = kind, metaId = "m", videoId = "v", stream = stream)

    private fun subtitle(lang: String, url: String = "https://s.example/$lang.srt") = SubtitleTrack(id = url, lang = lang, label = null, url = url, addonName = "S")

    private class Now {
        var ms = 1_000_000L
    }

    private inner class Player(
        request: PlayRequest = request(),
        val engine: Engine = Engine(),
        val source: Source = Source(),
        carried: PlayerChoices = PlayerChoices(),
        var staysOpen: Boolean = false,
        val host: Host = Host(),
        val store: Store = Store(),
    ) {
        val clock = Now()
        var closes = 0
        val chapters = ArrayList<Chapter>()
        val said = ArrayList<Playing>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = PlaybackSession(
            request, engine, host, carried, onChapters = { chapters += it }, onOver = { staysOpen }, onClose = { closes++ },
            source = source, prefs = PlayerPrefs(store), clock = { clock.ms }, film = FilmFirst(false, { clock.ms }) { said += it }, launch = { work -> scope.launch { work() } },
        )
        val ui get() = session.ui

        fun run(what: suspend PlaybackSession.() -> Unit) = apply { scope.launch { session.what() } }
        fun open() = run {
            load(null)
            attachSubtitles()
        }

        fun ticks(count: Int = 1) = apply {
            repeat(count) {
                clock.ms += 250
                session.tick()
            }
        }

        /** Opened, and playing at [atMs]. */
        fun playing(durationMs: Long = 100 * MIN, atMs: Long = 10 * MIN) = apply {
            open()
            engine.plays(durationMs, atMs)
            ticks()
        }
    }

    @Test
    fun theDownloadsHearHowTheFilmGoes() {
        val p = Player().playing()
        p.ticks(12)
        p.engine.starved = true
        p.ticks(14)
        p.engine.starved = false
        p.ticks(4)
        p.session.close()
        assertEquals(listOf(Playing.FILM, Playing.NEEDS_ALL, Playing.NOTHING), p.said)
    }

    // ---- Opening -----------------------------------------------------------------------------

    @Test
    fun aVideoGoesOnWhereItWasLeft() {
        val p = Player(source = Source().apply { resume = 12 * MIN }).open()
        assertEquals(12 * MIN, p.engine.opened.single().startMs)
        assertTrue(p.ui.waiting)
        assertTrue(p.source.reports.isEmpty())
        p.engine.plays(100 * MIN)
        p.ticks()
        assertFalse(p.ui.waiting)
        assertEquals(listOf(PlaybackEvent.STARTED), p.source.events)
        assertEquals(12 * MIN, p.source.reports.single().positionMs)
        assertEquals(1, p.source.remembered.size)
    }

    @Test
    fun aPlacePastTheEndOfThisFileStartsAtTheBeginning() {
        val p = Player(source = Source().apply { resume = 99 * MIN }).open()
        p.engine.plays(80 * MIN, atMs = 80 * MIN)
        p.ticks()
        assertEquals(0, p.engine.position)
        assertFalse(p.session.ended)
        p.ticks()
        assertEquals(listOf(PlaybackEvent.STARTED), p.source.events)
    }

    @Test
    fun theLinkIsFetchedInThePlayer() {
        val p = Player(request(url = "")).open()
        assertEquals(LINK, p.engine.opened.single().url)
        val failed = Player(request(url = ""), source = Source().apply { link = { throw CoreException.Network("Nobody has it.") } }).open()
        assertEquals("Nobody has it.", failed.ui.error)
        assertTrue(failed.engine.opened.isEmpty())
        val offline = Player(request(url = ""), source = Source().apply { online = false; link = { throw CoreException.Network("x") } }).open()
        assertEquals("You are offline.", offline.ui.error)
    }

    @Test
    fun aLinkThatComesAfterThePlayerWasClosedIsGivenBack() {
        val link = CompletableDeferred<PlayableStream>()
        val p = Player(request(url = ""), source = Source().apply { this.link = { link.await() } }).open()
        p.session.close()
        link.complete(PlayableStream(TORRENT_LINK, emptyMap()))
        assertTrue(p.engine.opened.isEmpty())
        assertTrue(TORRENT_LINK to false in p.source.givenBack)
    }

    @Test
    fun anAddonOpensOnlyWebAddresses() {
        for (url in listOf("/etc/passwd", "file:///etc/passwd", "C:\\Users\\a.mkv", "smb://a/b", "memory://x", "edl://%4%file")) {
            val p = Player(request(url = url)).open()
            assertEquals("This stream could not be played.", p.ui.error, url)
            assertTrue(p.engine.opened.isEmpty(), url)
        }
    }

    @Test
    fun aDownloadThatIsGoneIsSaid() {
        val p = Player(request(url = "/d/film.mkv", stream = null)).open()
        assertEquals("This file was moved or deleted.", p.ui.error)
        assertFalse(p.ui.canRetry)
        val there = Player(request(url = "/d/film.mkv", stream = null), host = Host().apply { files = setOf("/d/film.mkv") }).open()
        assertTrue(there.engine.opened.single().local)
    }

    @Test
    fun whatTheEngineCannotSendIsNotTried() {
        val p = Player(request(headers = mapOf("Cookie" to "c")), Engine().apply { refusal = "Not here." }).open()
        assertEquals("Not here.", p.ui.error)
        assertFalse(p.ui.canRetry)
        assertTrue(p.engine.opened.isEmpty())
    }

    @Test
    fun aFilmThatGetsReadyWhileNobodySeesItIsPaused() {
        val p = Player(host = Host().apply { seen = false }).open()
        p.engine.plays(100 * MIN)
        p.ticks()
        assertFalse(p.engine.playing)
    }

    // ---- Started with one click, away from the title's page ----------------------------------

    private fun quick(url: String = LINK, stream: StreamItem? = stream()) = request(url, stream).copy(orStreams = true)

    @Test
    fun aLinkThatIsTooOldIsRenewedWithoutAWord() {
        val p = Player(quick(), source = Source().apply { resume = 12 * MIN; link = { PlayableStream("https://a.example/new.mkv", emptyMap()) } }).open()
        p.engine.says(EngineState.ERROR)
        p.ticks()
        assertNull(p.ui.error)
        assertTrue(p.ui.waiting)
        assertEquals(listOf(LINK, "https://a.example/new.mkv"), p.engine.opened.map { it.url })
        assertEquals(12 * MIN, p.engine.opened.last().startMs)
        p.engine.plays(100 * MIN)
        p.ticks()
        assertEquals(0, p.closes)
        assertEquals("fresh", p.source.remembered.single().id)
    }

    @Test
    fun aStreamThatNoLongerWorksLeadsToTheTitlesStreams() {
        PlayerLauncher.otherStreamsShown()
        val p = Player(quick()).open()
        repeat(2) {
            assertEquals(0, p.closes)
            p.engine.says(EngineState.ERROR)
            p.ticks()
        }
        assertNull(p.ui.error)
        assertEquals(1, p.closes)
        assertEquals("v", PlayerLauncher.otherStreamsRequest.value?.videoId)
        // Nor does its addon know it any more, or a torrent brings no link.
        PlayerLauncher.otherStreamsShown()
        val gone = Player(quick(), source = Source().apply { fresh = { throw CoreException.NotFound("Gone.") } }).open()
        gone.engine.says(EngineState.ERROR)
        gone.ticks()
        assertNull(gone.ui.error)
        assertEquals(1, gone.closes)
        assertEquals("v", PlayerLauncher.otherStreamsRequest.value?.videoId)
        PlayerLauncher.otherStreamsShown()
        val nobody = Player(quick(url = ""), source = Source().apply { link = { throw CoreException.Network("Nobody has it.") } }).open()
        assertNull(nobody.ui.error)
        assertEquals(1, nobody.closes)
        assertTrue(nobody.engine.opened.isEmpty())
        PlayerLauncher.otherStreamsShown()
    }

    @Test
    fun whatFailsForAnotherReasonIsSaidAsAlways() {
        PlayerLauncher.otherStreamsShown()
        val offline = Player(quick(), source = Source().apply { online = false }).open()
        offline.engine.says(EngineState.ERROR)
        offline.ticks()
        assertEquals("You are offline.", offline.ui.error)
        val later = Player(quick()).playing()
        later.engine.says(EngineState.ERROR)
        later.ticks()
        assertEquals("Playback stopped: the server no longer answers.", later.ui.error)
        assertEquals(0, offline.closes + later.closes)
        assertNull(PlayerLauncher.otherStreamsRequest.value)
    }

    // ---- The end, and failures ---------------------------------------------------------------

    @Test
    fun theEndClosesThePlayerUnlessSomethingFollows() {
        val p = Player().playing(atMs = 99 * MIN + 50_000)
        p.engine.says(EngineState.ENDED)
        p.ticks()
        assertEquals(listOf(PlaybackEvent.STARTED, PlaybackEvent.ENDED), p.source.events)
        assertEquals(100 * MIN, p.source.reports.last().positionMs)
        assertEquals(1, p.closes)
        assertEquals(listOf(LINK to true), p.source.givenBack)

        val stays = Player(staysOpen = true).playing(atMs = 99 * MIN + 50_000)
        stays.engine.says(EngineState.ENDED)
        stays.ticks(3)
        assertEquals(0, stays.closes)
        assertTrue(stays.ui.over)
        assertFalse(stays.host.awake)
        assertEquals(1, stays.source.events.count { it == PlaybackEvent.ENDED })
    }

    @Test
    fun anEndInTheMiddleIsAFailure() {
        val p = Player().playing(atMs = 40 * MIN)
        p.engine.says(EngineState.ENDED)
        p.ticks()
        assertEquals("Playback stopped before the end.", p.ui.error)
        assertEquals(listOf(PlaybackEvent.STARTED, PlaybackEvent.STOPPED), p.source.events)
        assertEquals(40 * MIN, p.source.reports.last().positionMs)
        p.session.close()
        assertEquals(2, p.source.reports.size)
    }

    @Test
    fun aFaultInTheLastSecondsIsTheEnd() {
        val p = Player().playing(atMs = 100 * MIN - 3000)
        p.engine.says(EngineState.ERROR)
        p.ticks()
        assertNull(p.ui.error)
        assertEquals(PlaybackEvent.ENDED, p.source.events.last())
    }

    @Test
    fun whatWentWrongIsSaid() {
        fun failing(started: Boolean, change: Player.() -> Unit = {}, url: String = LINK): String? {
            val p = Player(request(url))
            if (started) p.playing() else p.open()
            p.change()
            p.engine.says(EngineState.ERROR)
            p.ticks()
            return p.ui.error
        }
        assertEquals("This stream could not be played.", failing(started = false))
        assertEquals("Playback stopped: the server no longer answers.", failing(started = true))
        assertEquals("You are offline.", failing(started = true, change = { source.online = false }))
    }

    @Test
    fun stoppedAtTheEndIsTheEndForAnEngineThatSaysNoMore() {
        val p = Player().playing(atMs = 100 * MIN - 1000)
        p.engine.says(EngineState.STOPPED)
        p.ticks()
        assertFalse(p.session.ended)
        p.ticks()
        assertTrue(p.session.ended)
        val middle = Player().playing(atMs = 40 * MIN)
        middle.engine.says(EngineState.STOPPED)
        middle.ticks(20)
        assertFalse(middle.session.ended)
        assertNull(middle.ui.error)
    }

    @Test
    fun tryAgainTakesAFreshLinkFromWhereItStopped() {
        val p = Player().playing(atMs = 40 * MIN)
        p.engine.says(EngineState.ERROR)
        p.ticks()
        p.source.link = { PlayableStream("https://a.example/fresh.mkv", emptyMap()) }
        p.run { retry() }
        assertNull(p.ui.error)
        assertEquals("https://a.example/fresh.mkv", p.engine.opened.last().url)
        assertEquals(40 * MIN, p.engine.opened.last().startMs)
        assertEquals("fresh", p.session.request.stream?.id)
        assertEquals(listOf(LINK to false), p.source.givenBack)
        p.engine.plays(100 * MIN)
        p.ticks()
        assertFalse(p.ui.waiting)
    }

    @Test
    fun tryAgainWithoutALinkSaysWhy() {
        val p = Player().open()
        p.engine.says(EngineState.ERROR)
        p.ticks()
        p.source.fresh = { throw CoreException.Network("The addon does not answer.") }
        p.run { retry() }
        assertEquals("The addon does not answer.", p.ui.error)
        assertEquals(1, p.engine.opened.size)
    }

    @Test
    fun aClipInThePlaceOfTheVideoIsNotPlayed() {
        val p = Player(request(stream = stream(size = 4_000_000_000))).open()
        p.engine.size = 3_000_000
        p.engine.plays(30_000)
        p.ticks()
        assertEquals("The video is not ready yet. Try again in a few minutes.", p.ui.error)
        assertTrue(p.source.reports.isEmpty())
        assertTrue(p.source.remembered.isEmpty())
        assertFalse(p.engine.playing)
        val torrent = Player(request(TORRENT_LINK, stream(size = 4_000_000_000))).open()
        torrent.engine.size = 3_000_000
        torrent.engine.plays(30_000)
        torrent.ticks()
        assertNull(torrent.ui.error)
    }

    @Test
    fun aClipThatComesWithTheFreshLinkIsNotPlayedEither() {
        val p = Player(request(stream = stream(size = 4_000_000_000)))
        p.engine.size = 3_900_000_000
        p.playing()
        p.engine.says(EngineState.ERROR)
        p.ticks()
        p.run { retry() }
        p.engine.size = 3_000_000
        p.engine.plays(30_000)
        p.ticks()
        assertEquals("The video is not ready yet. Try again in a few minutes.", p.ui.error)
        // The place in the film stays.
        assertTrue(p.source.reports.all { it.durationMs == 100 * MIN && it.positionMs == 10 * MIN })
    }

    // ---- Reports -----------------------------------------------------------------------------

    @Test
    fun nothingIsReportedBeforeTheLengthIsKnown() {
        val p = Player().playing(durationMs = 0, atMs = 1000)
        p.session.close()
        assertTrue(p.source.reports.isEmpty())
    }

    @Test
    fun pausingAndClosingKeepThePlace() {
        val p = Player().playing()
        p.session.togglePlay()
        p.session.seekTo(33 * MIN)
        p.session.close()
        p.session.close()
        assertEquals(listOf(PlaybackEvent.STARTED, PlaybackEvent.PAUSED, PlaybackEvent.STOPPED), p.source.events)
        assertEquals(33 * MIN, p.source.reports.last().positionMs)
        assertEquals(1, p.closes)
        assertEquals(1, p.engine.disposed)
    }

    @Test
    fun aStepNeverLeavesTheVideo() {
        val p = Player().playing(atMs = 5_000)
        p.session.seekBy(-10_000)
        assertEquals(0, p.engine.position)
        p.session.seekTo(100 * MIN - 4000)
        p.session.seekBy(10_000)
        assertEquals(100 * MIN - 1000, p.engine.position)
    }

    // ---- Tracks and subtitles ----------------------------------------------------------------

    @Test
    fun subtitlesComeInTheWantedLanguagesFirst() {
        val source = Source().apply {
            addons = flowOf(
                listOf(subtitle("fre"), subtitle("eng"), subtitle("eng", "https://s.example/2"), subtitle("eng", "https://s.example/3"), subtitle("pol"), subtitle("ger", "file:///etc/passwd"), subtitle("ger")),
            )
        }
        val p = Player(source = source, carried = PlayerChoices(subtitle = TrackChoice("en", null))).open()
        assertEquals(listOf("pol", "ger", "eng", "eng", "fre"), p.engine.subtitles.map { it.first.lang })
        assertEquals(listOf(false, false, true, false, false), p.engine.subtitles.map { it.second })
    }

    @Test
    fun savedSubtitlesAndThoseOfTheStreamGoFirst() {
        val carried = PlayerChoices(subtitle = TrackChoice("en", null))
        val saved = Source().apply {
            saved = listOf(subtitle("eng", "/d/film.srt"))
            addons = flowOf(listOf(subtitle("eng")))
        }
        val file = Player(request("/d/film.mkv", stream = null), source = saved, host = Host().apply { files = setOf("/d/film.mkv") }, carried = carried).open()
        assertEquals(listOf(true to true, false to false), file.engine.subtitles.map { it.first.local to it.second })

        val both = Source().apply { addons = flowOf(listOf(subtitle("eng"), subtitle("pol"))) }
        val stream = Player(request(stream = stream(subtitles = listOf(subtitle("eng")))), source = both, carried = carried).open()
        assertEquals(listOf("eng" to true, "pol" to false), stream.engine.subtitles.map { it.first.lang to it.second })
    }

    @Test
    fun eachAddonsFilesComeWhenItHasAnswered() {
        fun of(addon: String, count: Int, lang: String = "eng") = (1..count).map { SubtitleTrack("$it", lang, null, "https://$addon.example/$lang$it.srt", addon) }
        val answers = MutableSharedFlow<List<SubtitleTrack>>()
        val engine = Engine().apply { takesAllSubtitles = true }
        val p = Player(engine = engine, source = Source().apply { addons = answers }, carried = PlayerChoices(subtitle = TrackChoice("ro", null))).open()
        fun there() = engine.subtitles.groupingBy { (file, _) -> file.addon to file.lang }.eachCount()
        // The slow one is the first in the list, and it alone has the language.
        p.run { answers.emit(of("Quick", 40)) }
        assertEquals(mapOf(("Quick" to "eng") to 30), there())
        p.run { answers.emit(of("Slow", 40, "Română") + of("Slow", 40) + of("Quick", 40)) }
        assertEquals(mapOf(("Quick" to "eng") to 30, ("Slow" to "Română") to 30, ("Slow" to "eng") to 30), there())
        assertEquals(listOf("https://Slow.example/Română1.srt"), engine.subtitles.filter { it.second }.map { it.first.url })
        // What comes after that does not take its place.
        p.run { answers.emit(of("First", 1, "ron") + of("Slow", 40, "Română") + of("Slow", 40) + of("Quick", 40)) }
        assertEquals(1, engine.subtitles.count { it.second })
        assertEquals(91, engine.subtitles.size)
    }

    @Test
    fun subtitlesNeverStartByThemselves() {
        fun shown(forDownloads: List<String>, carried: PlayerChoices = PlayerChoices()): Pair<List<String>, String?> {
            val source = Source().apply { addons = flowOf(listOf(subtitle("eng"), subtitle("rum"))) }
            val own = stream(subtitles = listOf(subtitle("eng", "https://s.example/own.srt")))
            val engine = Player(request(stream = own), source = source, host = Host().apply { this.forDownloads = forDownloads }, carried = carried).open().engine
            return engine.subtitles.filter { it.second }.map { it.first.lang } to engine.opened.single().subtitleLanguage
        }
        for (languages in listOf(listOf("en"), listOf("ro", "en"), emptyList())) assertEquals(emptyList<String>() to null, shown(languages))
        // Unless they were chosen in the episode before: then in that language, and in no other.
        assertEquals(listOf("rum") to "ro", shown(listOf("en"), PlayerChoices(subtitle = TrackChoice("ro", "Other"))))
        assertEquals(emptyList<String>() to "hu", shown(listOf("en"), PlayerChoices(subtitle = TrackChoice("hu", null))))
    }

    @Test
    fun aTrackTheFileShowsByItselfIsTurnedOff() {
        fun track(id: Int, language: String?) = PlayerTrack(id, "Track $id", null, SubtitleTrackInfo(language, language, null, null))
        fun engine() = Engine().apply {
            texts = listOf(track(1, "eng"), track(2, null))
            textId = 1
        }
        val p = Player(engine = engine()).playing()
        assertEquals(-1, p.engine.textId)
        p.engine.textId = 2
        p.ticks()
        assertEquals(-1, p.engine.textId)
        // What is chosen stays, also when nobody knows its language.
        p.session.chooseSubtitle(2)
        p.ticks(20)
        assertEquals(2, p.engine.textId)
        assertNull(p.session.choices().subtitle)
        // One in another language than that of the episode before.
        val next = Player(engine = engine(), carried = PlayerChoices(subtitle = TrackChoice("ro", null))).playing().ticks(20)
        assertEquals(-1, next.engine.textId)
        val same = Player(engine = engine(), carried = PlayerChoices(subtitle = TrackChoice("en", "Full"))).playing().ticks(20)
        assertEquals(1, same.engine.textId)
    }

    /** The files of two episodes seldom name their tracks alike. */
    @Test
    fun anotherTrackInTheChosenLanguageTakesItsPlace() {
        fun track(id: Int, language: String, label: String?) = PlayerTrack(id, language, null, SubtitleTrackInfo(languageCode(language), languageName(language), label, null, subtitleKind(label)))
        val engine = Engine().apply {
            texts = listOf(track(1, "rum", null), track(2, "eng", "Forced"), track(3, "eng", "SDH"), track(4, "eng", null))
            textId = 1
        }
        val p = Player(engine = engine, carried = PlayerChoices(subtitle = TrackChoice("en", "Web"))).playing().ticks(20)
        assertEquals(4, engine.textId)
        assertEquals(TrackChoice("en", "Web"), p.session.choices().subtitle)
    }

    @Test
    fun aVideoThatIsOpenedAgainShowsNoneByItselfEither() {
        val engine = Engine().apply { texts = listOf(PlayerTrack(1, "Track 1", null, SubtitleTrackInfo("en", "English", null, null))) }
        val p = Player(engine = engine).playing().ticks(20)
        engine.textId = 1
        p.playing().ticks(20)
        assertEquals(-1, engine.textId)
    }

    @Test
    fun theMenuBeginsWithTheFavorites() {
        fun menu(forDownloads: List<String>, chosen: Int? = null): Pair<List<String>, List<String>> {
            val engine = Engine().apply { texts = listOf("ces", "deu", "eng", "spa", "rum").mapIndexed { i, code -> PlayerTrack(i, code, null, SubtitleTrackInfo(code, code, null, null)) } }
            val session = Player(engine = engine, host = Host().apply { this.forDownloads = forDownloads }).playing().session
            chosen?.let(session::chooseSubtitle)
            val (favorites, others) = session.menuContent(PlayerMenu.SUBTITLES).languages.partition { it.own }
            return favorites.map { it.native } to others.map { it.native }
        }
        assertEquals(listOf("Română", "English") to listOf("Čeština", "Deutsch", "Español"), menu(listOf("ro", "en")))
        assertEquals(listOf("Română", "English") to listOf("Čeština", "Deutsch", "Español"), menu(listOf("ro", "en"), chosen = 3), "a choice moves nothing")
        // Nobody has set any: those of the device (Polish, German) and English.
        for (languages in listOf(listOf("en"), emptyList())) assertEquals(listOf("Deutsch", "English") to listOf("Čeština", "Español", "Română"), menu(languages))
    }

    @Test
    fun aChoiceIsNotUndoneByFilesThatComeLate() {
        val late = CompletableDeferred<List<SubtitleTrack>>()
        val p = Player(source = Source().apply { addons = flow { emit(late.await()) } }, carried = PlayerChoices(subtitle = TrackChoice("en", null))).open()
        p.session.chooseSubtitle(-1)
        late.complete(listOf(subtitle("eng")))
        assertEquals(listOf(false), p.engine.subtitles.map { it.second })
        assertNull(p.session.choices().subtitle)
    }

    @Test
    fun theTracksOfTheEpisodeBeforeAreChosenAgain() {
        fun track(id: Int, language: String, label: String?) = PlayerTrack(id, language, null, SubtitleTrackInfo(language, language, label, null))
        val engine = Engine().apply {
            audio = listOf(track(1, "eng", null), track(2, "jpn", "Original"))
            texts = listOf(track(1, "eng", "Full"), track(2, "eng", "SDH"))
        }
        val carried = PlayerChoices(speed = 1.5f, audio = TrackChoice("ja", "Original"), subtitle = TrackChoice("en", "SDH"))
        val p = Player(engine = engine, carried = carried).playing()
        assertEquals(1.5f, engine.speed)
        assertEquals(2, engine.audioId)
        assertEquals(2, engine.textId)
        assertEquals(carried, p.session.choices())
    }

    @Test
    fun subtitlesThatWereTurnedOffStayOffInTheNextEpisode() {
        val engine = Engine().apply { textId = 3 }
        Player(engine = engine).playing()
        assertEquals(-1, engine.textId)
    }

    @Test
    fun aTrackThatIsOnlyANameIsReadForItsLanguage() {
        val engine = Engine().apply { texts = listOf(PlayerTrack(4, "Track 1"), PlayerTrack(5, "SDH - [English]")) }
        val p = Player(engine = engine).playing()
        p.session.chooseSubtitle(5)
        assertEquals("en", p.session.choices().subtitle?.language)
        p.session.chooseSubtitle(4)
        assertNull(p.session.choices().subtitle)
    }

    @Test
    fun anEngineThatTakesTheStyleLaterOpensTheVideoAgain() {
        val p = Player(engine = Engine().apply { takesStyle = false }).playing(atMs = 20 * MIN)
        p.session.togglePlay()
        p.run { setSubtitleStyle(SubtitleStyle(SubtitleSize.L)) }
        assertEquals(2, p.engine.opened.size)
        assertEquals(20 * MIN, p.engine.opened.last().startMs)
        assertEquals(SubtitleSize.L, p.engine.opened.last().style.size)
        assertFalse(p.engine.playing)
        val now = Player().playing()
        now.run { setSubtitleStyle(SubtitleStyle(SubtitleSize.L)) }
        assertEquals(1, now.engine.opened.size)
    }

    @Test
    fun chaptersAreToldOnce() {
        val p = Player(engine = Engine().apply { found = listOf(Chapter(0, "Intro")) }).playing()
        p.ticks(5)
        assertEquals(1, p.chapters.size)
    }

    // ---- Live --------------------------------------------------------------------------------

    private fun live(engine: Engine = Engine(), kind: String = "tv") = Player(request(kind = kind), engine).playing(durationMs = 0, atMs = 1000).ticks(20)

    @Test
    fun whatHasNoLengthIsLive() {
        val p = live()
        assertTrue(p.session.live.live)
        assertEquals(listOf(true to false), p.source.seen)
        assertTrue(p.source.remembered.isNotEmpty() || p.source.reports.isEmpty())
        assertFalse(live(kind = "movie").session.live.live)
        val radio = live(Engine().apply { picture = false }, kind = "movie")
        assertTrue(radio.session.live.live && radio.session.live.sound)
        assertFalse(radio.host.awake)
    }

    @Test
    fun aLiveStreamThatBreaksOffIsOpenedAnew() {
        val p = live()
        p.engine.says(EngineState.ENDED)
        p.ticks()
        assertTrue(p.session.live.reconnecting)
        assertTrue(p.ui.waiting)
        p.ticks(3)
        assertEquals(2, p.engine.opened.size)
        assertEquals(0, p.engine.opened.last().startMs)
        p.engine.plays(0, atMs = 500)
        p.ticks()
        assertFalse(p.ui.waiting)
        assertNull(p.ui.error)
    }

    @Test
    fun aLiveStreamThatStaysAwayIsGivenUp() {
        val p = live()
        repeat(600) {
            p.engine.says(EngineState.ERROR)
            p.ticks()
        }
        assertEquals("The live stream broke off.", p.ui.error)
        assertTrue(p.engine.opened.size in 8..20, "${p.engine.opened.size}")
    }

    @Test
    fun aFailureRightAfterItWasOpenedAnewCountsUnlessTheEngineIsBehind() {
        fun opened(old: Boolean): Int {
            val p = live(Engine(saysOldState = old))
            repeat(16) {
                p.engine.says(EngineState.ERROR)
                p.ticks()
            }
            return p.engine.opened.size
        }
        assertEquals(2, opened(old = true))
        assertTrue(opened(old = false) > 2)
    }

    @Test
    fun aLiveStreamThatGetsStuckIsOpenedAnew() {
        val p = live()
        p.engine.starved = true
        p.ticks(50)
        assertEquals(1, p.engine.opened.size)
        p.ticks(20)
        assertEquals(2, p.engine.opened.size)
        val film = Player().playing()
        film.engine.starved = true
        film.ticks(400)
        assertEquals(1, film.engine.opened.size)
        assertTrue(film.ui.buffering)
    }

    @Test
    fun aLiveStreamThatWasPausedForLongIsOpenedAnew() {
        val p = live()
        p.session.togglePlay()
        p.ticks(4)
        p.session.togglePlay()
        p.ticks(2)
        assertEquals(1, p.engine.opened.size)
        p.session.togglePlay()
        p.ticks(40)
        p.session.togglePlay()
        p.ticks(2)
        assertEquals(2, p.engine.opened.size)
    }

    // ---- The lock screen, a headset, a call --------------------------------------------------

    /** It plays, for [seconds]. */
    private fun Player.plays(seconds: Int) = repeat(seconds * 4) {
        if (engine.playing) engine.position += 250
        ticks()
    }

    @Test
    fun theSystemHearsWhatPlaysAndOnlyWhatIsNew() {
        val p = Player()
        p.open().ticks(3)
        assertNull(p.host.keys, "nothing plays yet")
        p.engine.plays(100 * MIN, 10 * MIN)
        p.plays(60)
        assertEquals(listOf(NowPlayingState(playing = true, 10 * MIN + 250, 100 * MIN, 1f, live = false, sound = false)), p.host.told)
        p.session.seekTo(50 * MIN)
        p.plays(5)
        assertEquals(2, p.host.told.size)
        assertEquals(50, p.host.told.last().positionMs / MIN)
        p.session.chooseSpeed(2f)
        p.ticks()
        assertEquals(2f, p.host.told.last().speed)
        p.session.togglePlay()
        assertFalse(p.host.told.last().playing)
        p.session.close()
        assertTrue(p.host.gone)
    }

    @Test
    fun theButtonsOfTheSystemAreThoseOfThePlayer() {
        val p = Player().playing()
        val keys = p.host.keys!!
        keys.play()
        assertTrue(p.engine.playing)
        keys.toggle()
        assertFalse(p.engine.playing)
        assertEquals(PlaybackEvent.PAUSED, p.source.events.last())
        keys.pause()
        assertFalse(p.engine.playing)
        keys.toggle()
        assertTrue(p.engine.playing)
        keys.seekBy(-10_000)
        assertEquals(10 * MIN - 10_000, p.engine.position)
        keys.seekTo(200 * MIN)
        assertEquals(100 * MIN - 1000, p.engine.position)
        assertEquals(emptyList<Boolean>(), p.engine.pictures)
        p.session.fail("x")
        keys.play()
        assertFalse(p.engine.playing)
    }

    @Test
    fun aFilmGoesOnWithoutItsPictureWhereNobodySeesIt() {
        val p = Player().playing()
        val keys = p.host.keys!!
        keys.pause()
        p.host.seen = false
        keys.play()
        assertTrue(p.engine.playing)
        assertEquals(listOf(false), p.engine.pictures)
        // It is not taken for radio.
        p.engine.picture = false
        p.plays(10)
        assertFalse(p.session.live.sound)
        assertTrue(p.engine.playing)
        keys.pause()
        keys.play()
        assertEquals(listOf(false), p.engine.pictures)
        p.host.seen = true
        p.session.seenAgain()
        p.session.seenAgain()
        assertEquals(listOf(false, true), p.engine.pictures)
        // A live stream with a picture stays paused.
        val live = live()
        live.host.keys!!.pause()
        live.host.seen = false
        live.host.keys!!.play()
        assertFalse(live.engine.playing)
        assertEquals(emptyList<Boolean>(), live.engine.pictures)
        // Radio does not care.
        val radio = live(Engine().apply { picture = false })
        radio.host.keys!!.pause()
        radio.host.seen = false
        radio.host.keys!!.play()
        assertTrue(radio.engine.playing)
        assertEquals(emptyList<Boolean>(), radio.engine.pictures)
    }

    @Test
    fun aCallPausesAndWhatWasPlayingGoesOn() {
        fun after(paused: Boolean = false, seen: Boolean = true, goOn: Boolean = true, touched: Boolean = false): Boolean {
            val p = Player().playing()
            val keys = p.host.keys!!
            if (paused) keys.pause()
            keys.interrupted()
            assertFalse(p.engine.playing)
            if (touched) repeat(2) { p.session.togglePlay() }
            p.host.seen = seen
            keys.interruptionOver(goOn)
            return p.engine.playing
        }
        assertTrue(after())
        assertFalse(after(paused = true), "it was paused before")
        assertFalse(after(goOn = false))
        assertFalse(after(seen = false))
        assertFalse(after(touched = true), "it was played and paused by hand meanwhile")
    }

    // ---- Torrents ----------------------------------------------------------------------------

    @Test
    fun aTorrentIsGivenBackWhenItIsOverAndHasWordsOfItsOwn() {
        val p = Player(request(TORRENT_LINK)).playing()
        p.session.leave(finished = true)
        assertEquals(listOf(TORRENT_LINK to true), p.source.givenBack)
        assertEquals(PlaybackEvent.ENDED, p.source.events.last())
        assertEquals(0, p.closes)
    }
}
