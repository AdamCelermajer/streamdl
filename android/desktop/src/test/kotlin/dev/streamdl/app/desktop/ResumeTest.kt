package dev.streamdl.app.desktop

import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.home.GoOn
import dev.streamdl.app.ui.home.goOn
import dev.streamdl.app.ui.streams.StreamsViewModel
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One click on "Continue watching": from the card to the player, or to the title's page. */
class ResumeTest {
    private object Sample : StreamCore by FakeCore() {
        var link: (StreamItem) -> PlayableStream = { PlayableStream("https://a.example/film.mkv", emptyMap()) }
        override suspend fun resolveStream(stream: StreamItem): PlayableStream = link(stream)
    }

    @BeforeTest
    fun start() {
        Platform.current = DesktopPlatform()
        CoreProvider.factory = { Sample }
        PlayerLauncher.otherStreamsShown()
    }

    @AfterTest
    fun end() = PlayerLauncher.otherStreamsShown()

    private fun target(id: String) = assertIs<GoOn.Stream>(
        goOn(LibraryItem(id, "movie", "Film", null, PosterShape.POSTER, id, null, null, 60_000, 600_000, 0.1f, null), file = null, online = true),
    ).target

    private fun played(id: String) = Sample.rememberStream(
        StreamItem(
            id = "last", name = null, description = null, source = StreamSource.Url("https://a.example/film.mkv"), filename = null, sizeBytes = null, headers = emptyMap(), bingeGroup = null,
            addonUrl = "https://a.example/manifest.json", addonName = "A", kind = "movie", metaId = id, videoId = id, playable = true, downloadable = true,
        ),
    )

    private fun <T> soon(block: suspend () -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun the_stream_of_last_time_goes_to_the_player() {
        played("a")
        val streams = StreamsViewModel()
        streams.resume(target("a"), orPage = true)
        val request = soon { streams.playRequests.first() }
        assertEquals(listOf("https://a.example/film.mkv", "a", "last"), listOf(request.url, request.videoId, request.stream?.id))
        assertTrue(request.orStreams)
        assertNull(PlayerLauncher.otherStreamsRequest.value)
    }

    @Test
    fun without_one_the_page_of_the_title_is_asked_for() {
        val streams = StreamsViewModel()
        streams.resume(target("b"), orPage = true)
        assertEquals("b", soon { PlayerLauncher.otherStreamsRequest.first { it != null } }?.metaId)
        assertNull(streams.state.value.target)
    }

    @Test
    fun one_without_a_link_leads_there_too_and_nothing_is_said() {
        played("c")
        Sample.link = { throw IOException("gone") }
        try {
            val streams = StreamsViewModel()
            streams.resume(target("c"), orPage = true)
            assertEquals("c", soon { PlayerLauncher.otherStreamsRequest.first { it != null } }?.metaId)
            assertNull(streams.state.value.target)
            assertNull(streams.state.value.notice)
        } finally {
            Sample.link = { PlayableStream("https://a.example/film.mkv", emptyMap()) }
        }
    }

    @Test
    fun on_the_title_s_page_the_list_opens_as_before() {
        val streams = StreamsViewModel()
        streams.resume(target("d"))
        assertEquals("d", soon { streams.state.first { it.target != null } }.target?.snapshot?.metaId)
        assertNull(PlayerLauncher.otherStreamsRequest.value)
        streams.close()
    }
}
