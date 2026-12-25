package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.live.startsAsSound
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpeningTest {
    private fun status(ahead: Long, size: Long) = TorrentStatus(found = true, people = 3, speedBps = 0, loaded = ahead, ahead = ahead, start = 0f, size = size)

    private fun request(url: String, kind: String = "movie", stream: StreamItem? = torrent) =
        PlayRequest(url = url, title = "T", kind = kind, metaId = "m", videoId = "v", stream = stream)

    private val torrent = StreamItem(
        id = "1", name = "One", description = null, source = StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList()),
        filename = null, sizeBytes = null, headers = emptyMap(), bingeGroup = null, addonUrl = "https://one.example/manifest.json", addonName = "One",
        kind = "movie", metaId = "m", videoId = "v", playable = true, downloadable = true,
    )

    @Test
    fun theLinkIsMissingOnlyWhereTheStreamCanBringIt() {
        assertTrue(request("").unresolved)
        assertFalse(request("", stream = null).unresolved)
        assertFalse(request("https://a.example/x.mkv").unresolved)
    }

    @Test
    fun aTorrentWithoutALinkOpensInTheVideoPlayer() {
        assertFalse(startsAsSound(request("", kind = "radio"), null))
        assertEquals(null, OtherPlayer.labelFor(request("")))
    }

    @Test
    fun theSeekBarShowsWhatIsOnTheDevice() {
        // A tenth of the file follows on the player's own 20 s of a 100 s video.
        assertEquals(30_000, loadedUntil(20_000, 100_000, status(100, 1000)))
        // Never past the end, and never less than the player has.
        assertEquals(100_000, loadedUntil(95_000, 100_000, status(100, 1000)))
        assertEquals(20_000, loadedUntil(20_000, 100_000, status(0, 1000)))
        // Not known: only what the player has.
        assertEquals(20_000, loadedUntil(20_000, 100_000, null))
        assertEquals(20_000, loadedUntil(20_000, -1, status(100, 1000)))
        assertEquals(20_000, loadedUntil(20_000, 100_000, status(100, 0)))
    }

    @Test
    fun afterAJumpTheOldAnswerDoesNotCount() {
        val part = LoadedPart(10_000)
        val before = status(300, 1000)
        assertEquals(45_000, part.until(15_000, 100_000, before))
        // Out of what is there: only what the player has, until the core is asked again.
        part.jumped(60_000, before)
        assertEquals(60_000, part.until(60_000, 100_000, before))
        assertEquals(62_000, part.until(62_000, 100_000, before))
        val after = status(100, 1000)
        assertEquals(72_000, part.until(62_000, 100_000, after))
        // Within it, forward and back: it ends where it ended.
        part.jumped(70_000, after)
        assertEquals(72_000, part.until(70_000, 100_000, after))
        part.jumped(60_500, after)
        assertEquals(72_000, part.until(60_500, 100_000, after))
        assertEquals(81_500, part.until(61_500, 100_000, status(200, 1000)))
        // Before the place of the last jump nothing is known.
        part.jumped(50_000, after)
        assertEquals(50_000, part.until(50_000, 100_000, after))
    }
}
