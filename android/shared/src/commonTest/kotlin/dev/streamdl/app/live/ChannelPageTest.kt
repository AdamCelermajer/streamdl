package dev.streamdl.app.live

import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.platform.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ChannelPageTest {
    private val now = Instant.parse("2026-12-23T20:30:00Z")

    private fun meta(kind: String, videos: List<Video> = emptyList(), defaultVideoId: String? = null) = MetaDetail(
        id = "ch", kind = kind, name = "Channel", poster = null, background = null, logo = null, description = null, releaseInfo = null,
        year = null, runtime = null, imdbRating = null, genres = emptyList(), cast = emptyList(), directors = emptyList(), videos = videos,
        defaultVideoId = defaultVideoId, inLibrary = false, watched = false, resumeVideoId = null, resumePositionMs = 0,
    )

    private fun video(id: String, released: String? = null, season: Int? = null, episode: Int? = null) =
        Video(id, "Title $id", season, episode, released, null, null, false, 0f)

    @Test
    fun channelsAndStations() {
        assertTrue(meta("tv", defaultVideoId = "ch").isChannelPage(false, now))
        assertTrue(meta("radio", defaultVideoId = "ch").isChannelPage(false, now))
        assertFalse(meta("movie", defaultVideoId = "ch").isChannelPage(false, now))
        assertFalse(meta("series", listOf(video("1", season = 1, episode = 1))).isChannelPage(true, now))
        // A station its addon calls a movie, once it was played.
        assertTrue(meta("movie", defaultVideoId = "ch").isChannelPage(true, now))
    }

    @Test
    fun aYouTubeChannelIsAListOfVideos() {
        val one = listOf(video("live", "2020-01-01T00:00:00Z"))
        assertTrue(meta("channel", one).isChannelPage(false, now))
        assertEquals("live", meta("channel", one).channelVideoId())
        assertFalse(meta("channel", one + video("b", "2020-02-01T00:00:00Z")).isChannelPage(false, now))
        // Recordings of a channel stay to be chosen from.
        assertFalse(meta("tv", one + video("b", "2020-02-01T00:00:00Z")).isChannelPage(false, now))
    }

    @Test
    fun aProgrammeIsNoListOfEpisodes() {
        val programme = meta(
            "tv", listOf(video("c", "2026-12-23T21:00:00Z"), video("a", "2026-12-23T19:00:00Z"), video("b", "2026-12-23T20:00:00Z")),
        )
        assertTrue(programme.isChannelPage(false, now))
        assertEquals("ch", programme.channelVideoId())
        assertEquals(OnNow("Title b", "Title c"), programme.onNow(now))
        assertNull(programme.onNow(Instant.parse("2026-12-23T18:00:00Z")))
        assertNull(meta("tv", defaultVideoId = "ch").onNow(now))
    }

    private class Store : KeyValueStore {
        val values = HashMap<String, String?>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String?) { values[key] = value }
        override fun getBoolean(key: String, default: Boolean) = default
        override fun putBoolean(key: String, value: Boolean) = Unit
    }

    @Test
    fun whatTheTitlesTurnedOutToBe() {
        val store = Store()
        val titles = LiveTitles { store }
        assertNull(titles.of("radios:1|QQ=="))
        titles.saw("radios:1|QQ==", live = true, sound = true)
        titles.saw("album", live = false, sound = true)
        titles.saw("film", live = false, sound = false)
        val again = LiveTitles { store }
        assertEquals(SeenAs(live = true, sound = true), again.of("radios:1|QQ=="))
        assertTrue(again.isLive("radios:1|QQ=="))
        assertFalse(again.isLive("album"))
        assertNull(again.of("film"))
        // It is a film after all.
        again.saw("album", live = false, sound = false)
        assertNull(LiveTitles { store }.of("album"))
        repeat(LiveTitles.MAX) { again.saw("ch$it", live = true, sound = false) }
        assertNull(LiveTitles { store }.of("radios:1|QQ=="))
        assertTrue(LiveTitles { store }.isLive("ch0"))
    }
}
