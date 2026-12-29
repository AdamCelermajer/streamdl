package dev.streamdl.app.ui.detail

import dev.streamdl.app.PretendCore
import dev.streamdl.app.PretendPlatform
import dev.streamdl.app.aMoment
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.onMain
import dev.streamdl.app.ui.streams.StreamsTarget
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.until
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Which films are asked for before the player is there ([dev.streamdl.app.platform.AppPlatform.warm]), and when. */
class WarmFilmTest {
    @BeforeTest
    fun start() = PretendCore.begin()

    private fun stream(id: String, source: StreamSource = StreamSource.Url("https://a.example/$id.mkv"), kind: String = "movie") = StreamItem(
        id = "last", name = null, description = null, source = source, filename = null, sizeBytes = null, headers = emptyMap(), bingeGroup = null,
        addonUrl = "a", addonName = "A", kind = kind, metaId = id, videoId = id, playable = true, downloadable = true,
    )

    private fun target(id: String, kind: String = "movie", channel: Boolean = false) = StreamsTarget(
        "Film", null,
        MetaSnapshot(
            metaId = id, kind = kind, name = "Film", year = null, poster = null, background = null, description = null,
            videoId = id, season = null, episode = null, episodeTitle = null, episodeOverview = null, episodeThumbnail = null,
        ),
        channel = channel,
    )

    @Test
    fun a_film_is_asked_for_before_the_player_is_sent_for() = onMain {
        PretendCore.played["a"] = stream("a")
        val streams = StreamsViewModel()
        streams.resume(target("a"))
        assertEquals("https://a.example/a.mkv", streams.playRequests.first().url)
        assertEquals(listOf("https://a.example/a.mkv"), PretendPlatform.warmed.toList())
        assertEquals(PretendPlatform.warmed.toList(), PretendPlatform.chosen.toList())
        assertEquals(0, PretendPlatform.cooled)
    }

    @Test
    fun a_channel_is_not_and_gets_the_connection_of_the_film_that_waits() = onMain {
        val streams = StreamsViewModel()
        val channels = listOf(target("b", kind = "tv"), target("b", channel = true))
        for (channel in channels) {
            PretendCore.played["b"] = stream("b")
            streams.resume(channel)
            streams.playRequests.first()
        }
        assertTrue(PretendPlatform.warmed.isEmpty())
        assertEquals(channels.size, PretendPlatform.cooled)
    }

    @Test
    fun a_station_that_its_addon_calls_a_movie_is_a_station() = onMain {
        PretendPlatform.isTv = true
        val film = "https://a.example/film.mkv"
        val page = page(StreamSource.Url(film))
        val id = page.state.value.meta!!.id
        LiveTitles.shared.saw(id, live = false, sound = true)
        try {
            page.setVisible(true)
            delay(1_000)
            val streams = StreamsViewModel()
            streams.resume(target(id))
            assertEquals(film, streams.playRequests.first().url)
            assertTrue(PretendPlatform.warmed.isEmpty())
            assertEquals(1, PretendPlatform.cooled)
        } finally {
            LiveTitles.shared.saw(id, live = false, sound = false)
        }
    }

    /** The page of a sample film, which was played with [last] before. */
    private suspend fun page(last: StreamSource): DetailViewModel {
        val film = PretendCore.discover(PretendCore.discoverCatalogs().first().let { DiscoverQuery(it.addonUrl, it.catalogId, "movie", null, 0) }).items.first()
        PretendCore.played[film.id] = stream(film.id, last)
        return DetailViewModel().apply {
            start("movie", film.id)
            state.first { it.directVideoId == film.id }
        }
    }

    @Test
    fun the_film_of_the_big_button_is_asked_for_once_on_a_television() = the_film_of_the_big_button(onTv = true)

    @Test
    fun and_everywhere_else() = the_film_of_the_big_button(onTv = false)

    private fun the_film_of_the_big_button(onTv: Boolean) = onMain {
        PretendPlatform.isTv = onTv
        val page = page(StreamSource.Url("https://a.example/film.mkv"))
        page.setVisible(true)
        aMoment()
        assertTrue(PretendPlatform.warmed.isEmpty(), "somebody may only be passing by")
        until { PretendPlatform.warmed.isNotEmpty() }
        // Back from the player: the page looks at the library again.
        page.setVisible(false)
        page.setVisible(true)
        delay(1_000)
        assertEquals(listOf("https://a.example/film.mkv"), PretendPlatform.warmed.toList())
        assertTrue(PretendPlatform.chosen.isEmpty(), "nobody has pressed anything")
    }

    @Test
    fun not_behind_the_player() = onMain {
        PretendPlatform.isTv = true
        page(StreamSource.Url("https://a.example/film.mkv")).setVisible(false)
        delay(1_000)
        assertTrue(PretendPlatform.warmed.isEmpty())
    }

    @Test
    fun not_a_torrent() = onMain {
        PretendPlatform.isTv = true
        page(StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList())).setVisible(true)
        delay(1_000)
        assertTrue(PretendPlatform.warmed.isEmpty())
    }

    @Test
    fun not_without_a_connection_and_the_page_says_nothing_of_it() = onMain {
        val page = page(StreamSource.Url("https://a.example/film.mkv"))
        PretendPlatform.online = false
        page.setVisible(true)
        delay(1_000)
        assertTrue(PretendPlatform.warmed.isEmpty())
        assertNull(page.state.value.error)
    }
}
