package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** [NextUp] with a clock, a core and a player of its own: an episode of 20 minutes, offered 24 s before its end. */
class NextUpTest {
    private class Clock {
        var now = 1_000_000L
        private val sleepers = ArrayList<Pair<Long, () -> Unit>>()

        suspend fun sleep(ms: Long) = suspendCancellableCoroutine { waiting ->
            val entry = Pair(now + ms) { waiting.resume(Unit) }
            sleepers += entry
            waiting.invokeOnCancellation { sleepers -= entry }
        }

        fun pass(ms: Long) {
            val until = now + ms
            while (true) {
                val first = sleepers.filter { it.first <= until }.minByOrNull { it.first } ?: break
                sleepers -= first
                now = first.first
                first.second()
            }
            now = until
        }
    }

    private val clock = Clock()
    private val list = listOf(episode(1, 1), episode(1, 2), episode(1, 3), episode(1, 4), episode(1, 5), episode(1, 6))

    private inner class Source : NextUpSource {
        var episodes: EpisodeList? = EpisodeList(list)
        val downloads = HashMap<String, String>()
        var last: StreamItem? = null
        var online = true
        var streams: suspend (String) -> List<StreamItem> = { video -> listOf(stream(link(video), id = video)) }
        var resolve: suspend (StreamItem) -> PlayableStream = { PlayableStream("https://cdn.example/${it.id}", emptyMap()) }
        var searches = 0
        val subtitles = ArrayList<Pair<String, StreamItem?>>()

        override suspend fun episodes(kind: String, metaId: String) = episodes
        override suspend fun download(metaId: String, videoId: String) = downloads[videoId]
        override suspend fun lastStream(metaId: String, videoId: String) = last
        override suspend fun streams(addonUrl: String, kind: String, metaId: String, videoId: String): List<StreamItem> {
            searches++
            return streams(videoId)
        }

        override suspend fun resolve(stream: StreamItem) = resolve.invoke(stream)
        val givenBack = ArrayList<String>()
        var mobileData = false
        override fun giveBack(url: String) {
            givenBack += url
        }

        override fun asksFirst(stream: StreamItem) = mobileData
        override fun isOnline() = online
        override fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?) {
            subtitles += videoId to stream
        }
    }

    private inner class Player : NextUpPlayer {
        val played = ArrayList<Pair<PlayRequest, Boolean>>()
        val chosen = ArrayList<Pair<PlayRequest, Boolean>>()
        var closed = 0

        override fun playNext(request: PlayRequest, finished: Boolean) {
            played += request to finished
            nextUp.start(request)
        }

        override fun chooseNext(request: PlayRequest, finished: Boolean) {
            chosen += request to finished
        }

        override fun closePlayer() {
            closed++
        }

        /** The links that were asked for ahead, and "" where that was taken back. */
        val warmed = ArrayList<String>()

        override fun warm(request: PlayRequest) {
            warmed += request.url
        }

        override fun cool() {
            warmed += ""
        }
    }

    private val source = Source()
    private val player = Player()
    private var autoplay = true
    private var today = Instant.parse("2026-06-01T12:00:00Z")
    private val nextUp: NextUp = NextUp(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), source = source, player = player, autoplay = { autoplay },
        watching = StillWatching(limit = 3), clock = { clock.now }, now = { today }, pause = { clock.sleep(it) },
    )

    private val card get() = nextUp.state.value.card
    private val length = 1_200_000L
    private val offered = length - 24_000

    private fun request(episode: Int = 1, url: String = "https://cdn.example/now", stream: StreamItem? = stream(link("now"))) = PlayRequest(
        url = url, title = "Show", subtitle = "S01E0$episode", kind = "series", metaId = "tt1", videoId = "tt1:1:$episode",
        poster = "poster", season = 1, episode = episode, stream = stream,
    )

    private fun at(ms: Long, speed: Float = 1f) = nextUp.onPosition(ms, length, speed)

    @Test
    fun theNextEpisodeStartsAtTheEnd() {
        nextUp.start(request())
        assertEquals("S01E02 - Episode 2", nextUp.state.value.next?.name)
        assertEquals("poster", nextUp.state.value.next?.showPicture)
        at(600_000)
        assertEquals(0, source.searches)
        // Looked for well before the card, once.
        at(offered - 60_000)
        at(offered - 59_000)
        assertEquals(1, source.searches)
        assertEquals(listOf("tt1:1:2" to "tt1:1:2"), source.subtitles.map { (video, stream) -> video to stream?.id }, "with the file that will be played")
        assertNull(card)
        at(offered)
        assertEquals(NextUpCard.Offer(24), card)
        at(length - 5_000, speed = 2f)
        assertEquals(NextUpCard.Offer(3), card)
        assertTrue(player.played.isEmpty())
        assertTrue(nextUp.onEnded())
        val (next, finished) = player.played.single()
        assertTrue(finished)
        assertEquals("tt1:1:2", next.videoId)
        assertEquals("https://cdn.example/tt1:1:2", next.url)
        assertEquals("S01E02 - Episode 2", next.subtitle)
        assertEquals(1 to 2, next.season to next.episode)
        assertEquals("Show", next.title)
        assertEquals("tt1:1:2", next.stream?.id)
        assertNull(card)
        assertEquals("S01E03 - Episode 3", nextUp.state.value.next?.name)
    }

    @Test
    fun aDownloadComesFirstAndNeedsNoConnection() {
        source.online = false
        source.downloads["tt1:1:2"] = "/files/2.mkv"
        nextUp.start(request(url = "/files/1.mkv", stream = null))
        at(offered)
        assertEquals(NextUpCard.Offer(24), card)
        assertTrue(nextUp.onEnded())
        assertEquals("/files/2.mkv", player.played.single().first.url)
        assertNull(player.played.single().first.stream)
        assertEquals(0, source.searches)
        // The next one is not downloaded: with no connection it is not offered, the player closes.
        at(offered)
        assertNull(card)
        assertFalse(nextUp.onEnded())
        assertEquals(1, player.played.size)
    }

    @Test
    fun theDownloadWasDeletedMeanwhile() {
        source.downloads["tt1:1:2"] = "/files/2.mkv"
        nextUp.start(request())
        at(offered)
        assertEquals(0, source.searches)
        source.downloads.clear()
        assertTrue(nextUp.onEnded())
        assertEquals("https://cdn.example/tt1:1:2", player.played.single().first.url)
    }

    @Test
    fun theSourceIsKeptAcrossADownloadedEpisode() {
        source.downloads["tt1:1:2"] = "/files/2.mkv"
        nextUp.start(request())
        nextUp.onEnded()
        at(offered)
        nextUp.onEnded()
        assertEquals(listOf("/files/2.mkv", "https://cdn.example/tt1:1:3"), player.played.map { it.first.url })
    }

    @Test
    fun noStreamOfThatSourceOpensTheList() {
        source.streams = { listOf(stream(link("other"), group = "a|720p")) }
        nextUp.start(request())
        at(offered)
        assertEquals(NextUpCard.Choose, card)
        assertTrue(player.chosen.isEmpty())
        assertTrue(nextUp.onEnded())
        assertEquals("tt1:1:2", player.chosen.single().first.videoId)
        assertTrue(player.chosen.single().second)
        assertTrue(player.played.isEmpty())
    }

    @Test
    fun chosenByHandBeforeTheEnd() {
        source.streams = { emptyList() }
        nextUp.start(request())
        nextUp.next()
        assertEquals("tt1:1:2" to false, player.chosen.single().let { it.first.videoId to it.second })
        nextUp.start(request())
        at(offered)
        nextUp.choose()
        assertEquals("tt1:1:2" to true, player.chosen.last().let { it.first.videoId to it.second })
    }

    @Test
    fun inTheSmallWindowTheQuestionWaits() {
        source.streams = { emptyList() }
        nextUp.small = true
        nextUp.start(request())
        assertTrue(nextUp.onEnded())
        assertEquals(NextUpCard.Choose, card)
        assertTrue(player.chosen.isEmpty())
        nextUp.small = false
        nextUp.choose()
        assertEquals(1, player.chosen.size)
    }

    @Test
    fun noSourceKnown() {
        // A file from the device: its stream is not known, and the last one may be another.
        source.last = stream(link("old"))
        nextUp.start(request(url = "/files/1.mkv", stream = null))
        at(offered)
        assertEquals(NextUpCard.Choose, card)
        // A stream after the app was restarted: the core remembers it.
        nextUp.start(request(stream = null))
        at(offered)
        assertEquals(NextUpCard.Offer(24), card)
    }

    @Test
    fun theLastEpisodeEndsAsAlways() {
        nextUp.start(request(episode = 6))
        assertNull(nextUp.state.value.next)
        at(offered)
        assertNull(card)
        nextUp.next()
        assertFalse(nextUp.onEnded())
        source.episodes = null
        nextUp.start(request().copy(metaId = "tt2"))
        assertFalse(nextUp.onEnded())
        assertTrue(player.played.isEmpty() && player.chosen.isEmpty() && player.closed == 0)
    }

    @Test
    fun cancelLetsTheEpisodeEnd() {
        nextUp.start(request())
        at(offered)
        nextUp.cancel()
        assertNull(card)
        at(offered + 5_000)
        assertNull(card)
        assertFalse(nextUp.onEnded())
        assertEquals(0, player.closed)
        assertTrue(player.played.isEmpty())
    }

    @Test
    fun offByTheSetting() {
        autoplay = false
        nextUp.start(request())
        at(offered)
        assertEquals(NextUpCard.Offer(null), card)
        assertFalse(nextUp.onEnded())
        assertTrue(player.played.isEmpty())
        nextUp.start(request())
        at(offered)
        clock.pass(5_000)
        nextUp.next()
        assertEquals(true, player.played.single().second)
    }

    @Test
    fun goingBackHidesTheCard() {
        nextUp.start(request())
        at(offered + 1_000)
        assertEquals(NextUpCard.Offer(23), card)
        at(offered - 300_000)
        assertNull(card)
        at(offered + 2_000)
        assertEquals(NextUpCard.Offer(22), card)
    }

    @Test
    fun knownCreditsAreCutShort() {
        nextUp.start(request())
        nextUp.onChapters(listOf(Chapter(0, "Part 1"), Chapter(1_100_000, "Credits")))
        at(1_099_000)
        assertNull(card)
        at(1_100_000)
        assertEquals(NextUpCard.Offer(10), card)
        at(1_109_500)
        assertEquals(NextUpCard.Offer(1), card)
        assertTrue(player.played.isEmpty())
        at(1_110_000)
        assertTrue(player.played.single().second)
        // Jumped into the middle of the credits: the full countdown from there.
        nextUp.onChapters(listOf(Chapter(1_100_000, "Credits")))
        at(1_150_000)
        assertEquals(NextUpCard.Offer(10), card)
        at(1_160_000)
        assertEquals(2, player.played.size)
    }

    @Test
    fun creditsPlayOnWhileThereIsNothingToGoOnWith() {
        source.streams = { emptyList() }
        nextUp.start(request())
        nextUp.onChapters(listOf(Chapter(1_100_000, "Credits")))
        at(1_100_000)
        at(1_150_000)
        assertEquals(NextUpCard.Choose, card)
        assertTrue(player.chosen.isEmpty())
        nextUp.onEnded()
        assertEquals(1, player.chosen.size)
    }

    @Test
    fun pressedEarlyItIsNotFinished() {
        nextUp.start(request())
        at(300_000)
        nextUp.next()
        assertEquals(false, player.played.single().second)
    }

    @Test
    fun pressedSeveralTimesQuickly() {
        nextUp.start(request())
        repeat(5) {
            nextUp.next()
            clock.pass(100)
        }
        assertEquals(listOf("tt1:1:2"), player.played.map { it.first.videoId })
        clock.pass(2_000)
        nextUp.next()
        assertEquals(listOf("tt1:1:2", "tt1:1:3"), player.played.map { it.first.videoId })
        // A press just after it changed by itself was meant for that change.
        clock.pass(10_000)
        nextUp.onEnded()
        nextUp.next()
        assertEquals("tt1:1:4", player.played.last().first.videoId)
        assertEquals(3, player.played.size)
    }

    @Test
    fun pressedWhileItIsBeingPrepared() {
        var ready = false
        source.resolve = { while (!ready) clock.sleep(1_000); PlayableStream("https://cdn.example/ready", emptyMap()) }
        nextUp.start(request())
        nextUp.next()
        assertEquals(NextUpCard.Working, card)
        nextUp.next()
        at(400_000)
        assertEquals(NextUpCard.Working, card)
        clock.pass(6_000)
        assertTrue(player.played.isEmpty())
        ready = true
        clock.pass(6_000)
        assertEquals("https://cdn.example/ready", player.played.single().first.url)
    }

    @Test
    fun preparedTooLongOpensTheList() {
        source.resolve = { clock.sleep(10 * 60_000); error("nobody shares it") }
        nextUp.start(request())
        nextUp.next()
        clock.pass(24_000)
        assertTrue(player.chosen.isEmpty())
        clock.pass(2_000)
        assertEquals(1, player.chosen.size)
    }

    @Test
    fun cancelledWhileItWorks() {
        source.resolve = { clock.sleep(10 * 60_000); error("nobody shares it") }
        nextUp.start(request())
        nextUp.next()
        nextUp.cancel()
        assertNull(card)
        clock.pass(60_000)
        assertTrue(player.chosen.isEmpty() && player.played.isEmpty())
        // That was the button, not the card: near the end it is offered as usual.
        at(offered)
        assertEquals(NextUpCard.Offer(24), card)
        // After the end there is nothing left to show.
        nextUp.onEnded()
        assertEquals(NextUpCard.Working, card)
        nextUp.cancel()
        assertEquals(1, player.closed)
    }

    @Test
    fun theConnectionIsLostAtTheEnd() {
        source.streams = { throw CoreException.Network("no connection") }
        nextUp.start(request())
        at(offered)
        source.online = false
        assertTrue(nextUp.onEnded())
        clock.pass(5_000)
        assertEquals(NextUpCard.Offline, card)
        assertTrue(player.played.isEmpty() && player.chosen.isEmpty())
        source.online = true
        source.streams = { video -> listOf(stream(link(video), id = video)) }
        clock.pass(5_000)
        nextUp.next()
        assertEquals("tt1:1:2", player.played.single().first.videoId)
    }

    @Test
    fun anAddonThatFailsIsAskedAgain() {
        source.streams = { throw CoreException.Network("busy") }
        nextUp.start(request())
        at(offered - 60_000)
        clock.pass(5_000)
        assertEquals(3, source.searches)
        source.streams = { video -> listOf(stream(link(video), id = video)) }
        clock.pass(15_000)
        at(offered - 40_000)
        at(offered)
        nextUp.onEnded()
        assertEquals(1, player.played.size)
        assertEquals(4, source.searches)
    }

    @Test
    fun anOldLinkIsAskedForAgain() {
        nextUp.start(request())
        at(offered)
        assertEquals(1, source.searches)
        // Paused for half an hour in between.
        clock.pass(30 * 60_000)
        nextUp.next()
        assertEquals(2, source.searches)
        assertEquals(1, player.played.size)
    }

    @Test
    fun isAnybodyStillWatching() {
        nextUp.start(request())
        repeat(3) {
            at(offered)
            nextUp.onEnded()
        }
        assertEquals("tt1:1:4", player.played.last().first.videoId)
        at(offered)
        assertEquals(NextUpCard.StillThere, card)
        assertTrue(nextUp.onEnded())
        assertEquals(NextUpCard.StillThere, card)
        clock.pass(60_000)
        assertEquals(3, player.played.size)
        nextUp.keepWatching()
        assertEquals("tt1:1:5", player.played.last().first.videoId)
        // And then it is asked after as many again.
        at(offered)
        assertTrue(card is NextUpCard.Offer)
    }

    @Test
    fun nobodyIsWatching() {
        nextUp.start(request())
        repeat(3) { nextUp.onEnded() }
        nextUp.onEnded()
        nextUp.cancel()
        assertEquals(1, player.closed)
        assertEquals(3, player.played.size)
    }

    @Test
    fun anyTouchCountsAsWatching() {
        nextUp.start(request())
        repeat(5) {
            nextUp.onEnded()
            nextUp.touched()
        }
        assertEquals(5, player.played.size)
    }

    @Test
    fun answeredBeforeTheEndTheCountdownGoesOn() {
        nextUp.start(request())
        repeat(3) { nextUp.onEnded() }
        at(offered)
        nextUp.keepWatching()
        at(offered + 1_000)
        assertEquals(NextUpCard.Offer(23), card)
    }

    @Test
    fun nothingStartsWhileThePlayerIsAway() {
        source.resolve = { clock.sleep(4_000).let { _ -> PlayableStream("https://cdn.example/2", emptyMap()) } }
        nextUp.start(request())
        nextUp.next()
        nextUp.setActive(false)
        clock.pass(5_000)
        assertTrue(player.played.isEmpty())
        nextUp.setActive(true)
        assertEquals(1, player.played.size)
        nextUp.stop()
    }

    @Test
    fun afterHoursOfSleepTheLinkIsAskedForAgain() {
        nextUp.start(request())
        at(offered - 60_000)
        source.resolve = { PlayableStream("https://cdn.example/fresh", emptyMap()) }
        // A look at another app: the link is still good.
        nextUp.setActive(false)
        today += 1.minutes
        nextUp.setActive(true)
        at(offered - 50_000)
        assertEquals(1, source.searches)
        // The night: the clock does not move while the device sleeps.
        nextUp.setActive(false)
        today += 8.hours
        nextUp.setActive(true)
        nextUp.next()
        assertEquals("https://cdn.example/fresh", player.played.single().first.url)
    }

    @Test
    fun anEpisodeWithoutADateIsOnlyOfferedWithAStream() {
        source.episodes = EpisodeList(listOf(episode(1, 1), episode(1, 2, released = null)))
        source.streams = { emptyList() }
        nextUp.start(request())
        at(offered)
        assertNull(card)
        assertFalse(nextUp.onEnded())
        source.streams = { video -> listOf(stream(link(video), id = video)) }
        nextUp.start(request())
        at(offered)
        assertEquals(NextUpCard.Offer(24), card)
    }

    @Test
    fun aGapInTheDownloadsDoesNotStartByItself() {
        source.online = false
        source.episodes = EpisodeList(listOf(episode(1, 1), episode(1, 3)), complete = false)
        source.downloads["tt1:1:3"] = "/files/3.mkv"
        nextUp.start(request(url = "/files/1.mkv", stream = null))
        at(offered)
        assertEquals(NextUpCard.Offer(null), card)
        assertFalse(nextUp.onEnded())
        assertTrue(player.played.isEmpty())
    }

    @Test
    fun playedAgainAfterTheEnd() {
        source.resolve = { clock.sleep(10 * 60_000); error("nobody shares it") }
        nextUp.start(request())
        repeat(3) { nextUp.touched() }
        assertTrue(nextUp.onEnded())
        nextUp.cancel()
        nextUp.start(request())
        source.online = false
        assertTrue(nextUp.onEnded())
        assertEquals(NextUpCard.Offline, card)
        nextUp.onReplay()
        assertNull(card)
        at(10_000)
        assertNull(card)
    }

    @Test
    fun theTrackThatIsMostAlike() {
        val tracks = listOf(TrackChoice("ja", "Stereo"), TrackChoice("en", "Commentary"), TrackChoice("en", "Stereo"), TrackChoice(null, "Extra"))
        assertEquals(2, similarTrack(TrackChoice("en", "Stereo"), tracks))
        assertEquals(1, similarTrack(TrackChoice("EN", "5.1"), tracks))
        assertEquals(0, similarTrack(TrackChoice("ja", null), tracks))
        assertEquals(3, similarTrack(TrackChoice(null, "extra"), tracks))
        assertNull(similarTrack(TrackChoice("fr", "Stereo"), tracks))
        assertNull(similarTrack(TrackChoice(null, null), tracks))
        assertNull(sameTrack(TrackChoice("en", "5.1"), tracks))
        assertNull(sameTrack(TrackChoice("en", null), tracks))
    }

    @Test
    fun choicesGoToTheirVideoOnly() {
        CarriedChoices.keepFor("tt1", "tt1:1:2", PlayerChoices(1.5f, TrackChoice("en", null)))
        assertEquals(1.5f, CarriedChoices.of("tt1", "tt1:1:2").speed)
        assertEquals(PlayerChoices(), CarriedChoices.of("tt1", "tt1:1:3"))
    }

    /** A torrent that was found and is not played must not be fetched any more. */
    @Test
    fun aLinkThatIsNotUsedIsGivenBack() {
        nextUp.start(request())
        at(offered)
        nextUp.cancel()
        assertTrue(source.givenBack.isEmpty())
        nextUp.stop()
        assertEquals(listOf("https://cdn.example/tt1:1:2"), source.givenBack)

        // The one that plays is the player's.
        source.givenBack.clear()
        nextUp.start(request())
        at(offered)
        assertTrue(nextUp.onEnded())
        assertEquals("https://cdn.example/tt1:1:2", player.played.single().first.url)
        assertTrue(source.givenBack.isEmpty())

        // The download was finished in the meantime: the link is not needed.
        nextUp.start(request(episode = 2))
        at(offered)
        source.downloads["tt1:1:3"] = "/files/3.mkv"
        nextUp.next()
        clock.pass(2_000)
        nextUp.next()
        assertEquals("/files/3.mkv", player.played.last().first.url)
        assertEquals(listOf("https://cdn.example/tt1:1:3"), source.givenBack)
    }

    @Test
    fun mobileDataIsAskedAbout() {
        source.mobileData = true
        var fetched = 0
        source.resolve = { fetched++; PlayableStream("https://cdn.example/${it.id}", emptyMap()) }
        nextUp.start(request())
        at(offered - 60_000)
        at(offered)
        assertEquals(NextUpCard.MobileData, card)
        // Never by itself, also not at the end.
        assertTrue(nextUp.onEnded())
        assertEquals(NextUpCard.MobileData, card)
        assertEquals(0, fetched)
        assertTrue(player.played.isEmpty())
        // "Play now" is the yes; for this episode only.
        nextUp.next()
        assertEquals("tt1:1:2", player.played.single().first.videoId)
        clock.pass(5_000)
        at(offered)
        assertEquals(NextUpCard.MobileData, card)
        assertEquals(1, fetched)
        // Back on Wi-Fi: as usual.
        source.mobileData = false
        at(offered + 1_000)
        assertTrue(card is NextUpCard.Offer)
        // Wi-Fi goes after the link was found: asked again.
        source.mobileData = true
        at(offered + 2_000)
        assertEquals(NextUpCard.MobileData, card)
        assertTrue(nextUp.onEnded())
        assertEquals(1, player.played.size)
        nextUp.next()
        assertEquals("tt1:1:3", player.played.last().first.videoId)
    }

    @Test
    fun theNextOneIsAskedForAheadOnce() {
        val second = "https://cdn.example/tt1:1:2"
        fun loaded(ms: Long) = nextUp.onPosition(ms, length, 1f, isLoaded = true)
        nextUp.start(request())
        // The film that plays still needs its server.
        at(offered - 60_000)
        assertTrue(player.warmed.isEmpty())
        loaded(offered - 50_000)
        loaded(offered)
        assertEquals(listOf(second), player.warmed)
        // It is the player's when it is played.
        nextUp.onEnded()
        assertEquals(second, player.played.single().first.url)
        assertEquals(listOf(second), player.warmed)
        nextUp.stop()
        assertEquals(listOf(second), player.warmed)
    }

    @Test
    fun whatWasAskedForAheadIsTakenBack() {
        val second = "https://cdn.example/tt1:1:2"
        fun loaded(ms: Long) = nextUp.onPosition(ms, length, 1f, isLoaded = true)
        nextUp.start(request())
        loaded(offered)
        nextUp.cancel()
        loaded(offered + 1_000)
        assertEquals(listOf(second, ""), player.warmed)

        // The player is closed; or it goes back to a place that has to be loaded.
        player.warmed.clear()
        nextUp.start(request())
        loaded(offered)
        nextUp.stop()
        assertEquals(listOf(second, ""), player.warmed)
        nextUp.start(request())
        loaded(offered)
        at(300_000)
        at(301_000)
        assertEquals(listOf(second, "", second, ""), player.warmed)
        loaded(offered)
        assertEquals(second, player.warmed.last())

        // The download was finished in the meantime.
        player.warmed.clear()
        source.downloads["tt1:1:2"] = "/files/2.mkv"
        nextUp.next()
        assertEquals("/files/2.mkv", player.played.single().first.url)
        assertEquals(listOf(""), player.warmed)
    }

    @Test
    fun whatIsNotAskedForAhead() {
        fun loaded(ms: Long) = nextUp.onPosition(ms, length, 1f, isLoaded = true)
        // A link that is no longer young.
        nextUp.start(request())
        at(offered)
        clock.pass(11 * 60_000)
        loaded(offered)
        // A file, and what costs money.
        source.downloads["tt1:1:2"] = "/files/2.mkv"
        nextUp.start(request())
        loaded(offered)
        source.downloads.clear()
        source.mobileData = true
        nextUp.start(request())
        loaded(offered)
        assertTrue(player.warmed.isEmpty())
    }

    /** The button long before the end: also there nothing is fetched before the yes. */
    @Test
    fun mobileDataIsAskedAboutAfterTheButton() {
        source.mobileData = true
        nextUp.start(request())
        at(60_000)
        nextUp.next()
        assertEquals(NextUpCard.MobileData, card)
        nextUp.cancel()
        assertNull(card)
        clock.pass(5_000)
        nextUp.next()
        clock.pass(5_000)
        nextUp.next()
        val (next, finished) = player.played.single()
        assertEquals("tt1:1:2", next.videoId)
        assertFalse(finished)
    }
}
