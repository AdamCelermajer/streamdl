package dev.streamdl.app.player

import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OtherPlayerTest {
    private val hour = 3_600_000L

    @Test
    fun whereItStopped() {
        assertEquals(OutsideStop(600_000, hour, ended = false), outsideStop(600_000, hour, saysEnded = false))
        // It does not know the length: the place still counts.
        assertEquals(OutsideStop(600_000, 0, ended = false), outsideStop(600_000, null, saysEnded = false))
        // Players that stop at the end without saying so.
        assertEquals(OutsideStop(hour, hour, ended = true), outsideStop(hour - 500, hour, saysEnded = false))
        assertEquals(OutsideStop(hour, hour, ended = true), outsideStop(hour + 900, hour, saysEnded = false))
        // MX Player and mpv leave the place out then.
        assertEquals(OutsideStop(0, 0, ended = true), outsideStop(null, null, saysEnded = true))
    }

    @Test
    fun aChannelHasNoPlace() {
        val stop = OutsideStop(600_000, 0, ended = false)
        assertTrue(hasPlace("movie", stop, seenLive = false))
        // A station its addon calls a movie, once it was heard here.
        assertFalse(hasPlace("movie", stop, seenLive = true))
        assertFalse(hasPlace("tv", stop, seenLive = false))
        assertFalse(hasPlace("tv", stop.copy(durationMs = hour), seenLive = false))
        assertFalse(hasPlace("channel", stop, seenLive = false))
        // A video of a YouTube channel.
        assertTrue(hasPlace("channel", stop.copy(durationMs = hour), seenLive = false))
    }

    @Test
    fun aSavedPlaceIsNotLostToAnEmptyAnswer() {
        assertNull(outsideStop(null, null, saysEnded = false))
        assertNull(outsideStop(0, hour, saysEnded = false))
        assertNull(outsideStop(-1, -1, saysEnded = false))
    }

    @Test
    fun theReportIsThatOfTheVideo() {
        val request = PlayRequest(url = "https://cdn.example/x.mkv", title = "Show", kind = "series", metaId = "tt1", videoId = "tt1:1:2", season = 1, episode = 2)
        val report = outsideReport(request, OutsideStop(5, 10, ended = false), PlaybackEvent.STOPPED)
        assertEquals(listOf("series", "tt1", "tt1:1:2", "Show", 1, 2, 5L, 10L, PlaybackEvent.STOPPED), report.run { listOf(kind, metaId, videoId, name, season, episode, positionMs, durationMs, event) })
    }

    @Test
    fun onlyLinksGoOutside() {
        fun stream(source: StreamSource, playable: Boolean = true) = StreamItem(
            id = "1", addonName = "", addonUrl = "", kind = "movie", metaId = "tt1", videoId = "tt1", name = null, description = null, source = source,
            playable = playable, downloadable = true, headers = emptyMap(), filename = null, sizeBytes = null, bingeGroup = null,
        )
        val torrent = StreamSource.Torrent("0123456789012345678901234567890123456789", null, emptyList())
        assertTrue(canGoOutside(stream(StreamSource.Url("https://cdn.example/x.mkv")), fetchedHere = false))
        // Fetched by the app it is an address only the app's player keeps alive.
        assertFalse(canGoOutside(stream(torrent), fetchedHere = true))
        assertFalse(canGoOutside(stream(torrent, playable = false), fetchedHere = false))
        assertFalse(canGoOutside(stream(StreamSource.External("https://www.youtube.com/watch?v=x")), fetchedHere = false))
    }
}
