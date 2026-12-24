package dev.streamdl.app.live

import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.player.PlayRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveRulesTest {
    private val hls = LiveSigns(endless = true, playlist = true)
    private val address = LiveSigns(endless = true)

    @Test
    fun thePlayerDecidesNotTheType() {
        // A recording in the list of a channel.
        assertFalse(isLive("tv", LiveSigns(endless = false, playlist = true)))
        assertFalse(isLive("radio", LiveSigns(endless = false, audioOnly = true)))
        assertTrue(isLive("tv", hls))
        assertTrue(isLive("tv", address))
        assertTrue(isLive("whatever the addon says", hls))
        // A match or a channel under "movie".
        assertTrue(isLive("movie", hls))
    }

    @Test
    fun aFilmWithoutALengthIsNoChannel() {
        assertFalse(isLive("movie", address))
        assertFalse(isLive("Series", address))
        // A film that is converted while it is watched.
        assertFalse(isLive("movie", hls.copy(growing = true)))
        // The same playlist of a channel is an event that is recorded from its start.
        assertTrue(isLive("tv", hls.copy(growing = true)))
    }

    @Test
    fun aRadioStationIsLiveWhateverItIsCalled() {
        assertTrue(isLive("movie", address.copy(audioOnly = true)))
        assertTrue(isLive("music", address.copy(audioOnly = true)))
        // Some name a length that means nothing.
        assertTrue(isLive("movie", LiveSigns(endless = false, audioOnly = true, station = true)))
        // An album or an episode of a podcast has an end.
        assertFalse(isLive("music", LiveSigns(endless = false, audioOnly = true)))
    }

    @Test
    fun aSeekBarOnlyForAWindowWorthIt() {
        assertFalse(hasLiveWindow(seekable = true, windowMs = 30_000))
        assertTrue(hasLiveWindow(seekable = true, windowMs = 30 * 60_000))
        assertFalse(hasLiveWindow(seekable = false, windowMs = 30 * 60_000))
    }

    @Test
    fun afterAPause() {
        assertFalse(isStaleAfterPause(playlist = false, pausedMs = 1_000))
        assertTrue(isStaleAfterPause(playlist = false, pausedMs = 60_000))
        assertFalse(isStaleAfterPause(playlist = true, pausedMs = 60_000))
    }

    @Test
    fun reconnectsAtGrowingDistancesAndGivesUp() {
        val r = Reconnects(giveUpMs = 60_000)
        assertFalse(r.active)
        var now = 1_000L
        val waits = ArrayList<Long>()
        while (true) {
            val wait = r.next(now) ?: break
            assertTrue(r.active)
            waits += wait
            now += wait + 500 // the try fails after half a second
        }
        assertEquals(listOf(300L, 1_000L, 2_000L, 4_000L, 8_000L, 8_000L), waits.take(6))
        assertTrue(now - 1_000 in 60_000..70_000, "gave up after $now")
    }

    @Test
    fun aStreamThatIsBackForGoodStartsAnew() {
        val r = Reconnects(giveUpMs = 60_000)
        r.next(0)
        r.next(1_000)
        r.playing(2_000)
        // Two seconds of sound are not "back".
        assertEquals(2_000L, r.next(4_000))
        r.playing(6_000)
        r.settle(10_000)
        assertTrue(r.active)
        r.settle(17_000)
        assertFalse(r.active)
        assertEquals(300L, r.next(500_000))
    }

    @Test
    fun aStreamThatComesAndGoesIsGivenUp() {
        val r = Reconnects(giveUpMs = 60_000)
        var now = 0L
        var tries = 0
        while (r.next(now) != null) {
            r.playing(now + 1_000)
            now += 3_000
            tries++
            assertTrue(tries < 100)
        }
        assertEquals(60_000L, now)
    }

    @Test
    fun songs() {
        assertEquals(Song("Heroes", "David Bowie"), songOf("David Bowie - Heroes", "Radio One"))
        assertEquals("David Bowie - Heroes", songOf(" David Bowie - Heroes ", null)!!.line)
        assertEquals(Song("News at ten", null), songOf("News at ten", "Radio One"))
        // Only the first dash with spaces around it parts the two.
        assertEquals(Song("Song - Live", "Jay-Z"), songOf("Jay-Z - Song - Live", null))
        assertEquals(Song("Rock & Roll", "Led Zeppelin"), songOf("Led Zeppelin - Rock &amp; Roll", null))
        assertEquals(Song("Africa", "Toto"), songOf("""Toto - text="Africa" song_spot="M" MediaBaseId="0"""", null))
        for (nothing in listOf(null, "", "  -  ", " - ", "Radio One", "RADIO ONE", "https://radio.example/", "...")) assertNull(songOf(nothing, "Radio One"), "$nothing")
        assertEquals("Radio One", songOf(" - Radio One", null)?.line)
        assertNull(songOf(" - Radio One", "Radio One"))
    }

    @Test
    fun kinds() {
        assertEquals(listOf("TV", "Movies", "Series", "Channels", "Radio", "Music", "Podcasts", "Kyuchek", "IPTV"), listOf("tv", "movie", "series", "channel", "radio", "music", "podcast", "kyuchek", "iptv").map(Kinds::label))
        assertEquals(PosterShape.SQUARE, Kinds.shape("tv", PosterShape.POSTER))
        assertEquals(PosterShape.LANDSCAPE, Kinds.shape("tv", PosterShape.LANDSCAPE))
        assertEquals(PosterShape.POSTER, Kinds.shape("movie", PosterShape.POSTER))
        assertEquals(PosterShape.SQUARE, Kinds.shape("podcast", PosterShape.POSTER))
    }

    private fun request(kind: String, url: String = "https://a.example/x", season: Int? = null, episode: Int? = null) =
        PlayRequest(url = url, title = "T", kind = kind, metaId = "m", videoId = "v", season = season, episode = episode)

    @Test
    fun whatOpensAsSound() {
        assertTrue(startsAsSound(request("radio"), null))
        assertTrue(startsAsSound(request("podcast", "/files/episode.mp3"), null))
        assertFalse(startsAsSound(request("movie"), null))
        assertFalse(startsAsSound(request("tv"), null))
        // A station its addon calls a movie, from the second time on.
        assertTrue(startsAsSound(request("movie"), SeenAs(live = true, sound = true)))
        // "music" is as often a clip.
        assertFalse(startsAsSound(request("music"), null))
        assertTrue(startsAsSound(request("music", "https://a.example/song.mp3?key=1"), null))
        assertFalse(startsAsSound(request("music", "https://a.example/song.mp3"), SeenAs(live = true, sound = false)))
    }

    @Test
    fun whatGoesOnAsSound() {
        assertTrue(continuesAsSound(request("movie"), live = true))
        assertTrue(continuesAsSound(request("music"), live = false))
        // The next chapter of an audio book comes only in the video player.
        assertFalse(continuesAsSound(request("series", season = 1, episode = 2), live = false))
        assertFalse(continuesAsSound(request("series"), live = false))
    }
}
