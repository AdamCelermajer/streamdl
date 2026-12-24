package dev.streamdl.app.live

import dev.streamdl.app.player.PlayRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ListeningTest {
    private fun request(url: String = "https://a.example/live") = PlayRequest(url = url, title = "Station", subtitle = "Episode 3", kind = "podcast", metaId = "s", videoId = "s")

    @Test
    fun lineSaysWhatMattersMost() {
        val now = ListenState(request())
        assertEquals("Loading", now.line())
        assertEquals("Episode 3", now.copy(loading = false).line())
        val live = now.copy(loading = false, live = true)
        assertEquals("Live", live.line())
        assertEquals("A - B", live.copy(song = Song("B", "A")).line())
        assertEquals("Paused", live.copy(song = Song("B", "A"), playing = false).line())
        assertEquals("Reconnecting", live.copy(song = Song("B", "A"), reconnecting = true).line())
        assertEquals("Gone", live.copy(reconnecting = true, error = "Gone").line())
    }

    @Test
    fun clock() {
        assertEquals("0:00", clockText(-5))
        assertEquals("4:07", clockText(247_900))
        assertEquals("1:02:45", clockText(3_765_000))
    }

    /** What the app fetches itself is waited for in the video player, which says how that goes. */
    @Test
    fun torrentsStayInTheVideoPlayer() {
        val torrent = request("http://127.0.0.1:4000/0123456789abcdef0123456789abcdef/1/video.mp3")
        assertFalse(startsAsSound(torrent, SeenAs(live = false, sound = true)))
        assertFalse(continuesAsSound(torrent, live = false))
    }
}
