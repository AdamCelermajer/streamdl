package dev.streamdl.app.ui.home

import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.ui.OfflineFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a click on "Continue watching" starts on a computer, and what its cards show. */
class GoOnTest {
    private fun item(
        videoId: String? = "tt1", positionMs: Long = 60_000, kind: String = "movie", season: Int? = null, episode: Int? = null, poster: String? = "poster",
    ) = LibraryItem(
        id = "tt1", kind = kind, name = "Film", poster = poster, posterShape = PosterShape.POSTER, videoId = videoId, season = season, episode = episode,
        positionMs = positionMs, durationMs = 600_000, progress = positionMs / 600_000f, lastWatched = null,
    )

    private fun video(id: String, thumbnail: String?) =
        Video(id = id, title = "The Second", season = 1, episode = 2, released = null, overview = null, thumbnail = thumbnail, watched = false, progress = 0f)

    private fun meta(background: String? = "wide", videos: List<Video> = emptyList(), logo: String? = "logo") = MetaDetail(
        id = "tt1", kind = "movie", name = "Film", poster = "poster", background = background, logo = logo, description = "Long.", releaseInfo = "2010", year = 2010,
        runtime = "15 min", imdbRating = "7.4", genres = listOf("A", "B", "C"), cast = emptyList(), directors = emptyList(), videos = videos,
        defaultVideoId = null, inLibrary = false, watched = false, resumeVideoId = null, resumePositionMs = 0,
    )

    @Test
    fun aFilmGoesOnWithItsStreamOfLastTime() {
        val target = assertIs<GoOn.Stream>(goOn(item(), file = null, online = true)).target
        assertEquals("tt1" to "tt1", target.snapshot.metaId to target.snapshot.videoId)
        assertNull(target.subtitle)
        // Some accounts do not say which video of a film it was.
        assertEquals("tt1", assertIs<GoOn.Stream>(goOn(item(videoId = null), null, online = true)).target.snapshot.videoId)
    }

    @Test
    fun anEpisodeSaysWhichItIs() {
        val stopped = item("tt1:1:2", kind = "series", season = 1, episode = 2)
        assertEquals("S01E02 - The Second", assertIs<GoOn.Stream>(goOn(stopped, null, true, "The Second")).target.subtitle)
        val target = assertIs<GoOn.Stream>(goOn(stopped, null, true)).target
        assertEquals("S01E02", target.subtitle)
        assertEquals(listOf<Any?>("tt1:1:2", 1, 2), target.snapshot.run { listOf<Any?>(videoId, season, episode) })
    }

    @Test
    fun aDownloadPlaysFromTheDeviceAlsoOffline() {
        val file = OfflineFile("d", "/v/film.mkv")
        for (online in listOf(true, false)) {
            val request = assertIs<GoOn.File>(goOn(item(), file, online)).request
            assertEquals("/v/film.mkv", request.url)
            assertTrue(request.orStreams)
        }
        assertEquals(GoOn.Offline, goOn(item(), null, online = false))
    }

    @Test
    fun withoutAPlaceToGoOnFromThePageOpens() {
        assertEquals(GoOn.Page, goOn(item("tt1:1:2", positionMs = 0, kind = "series"), OfflineFile("d", "/v/a.mkv"), true))
        assertEquals(GoOn.Page, goOn(item(videoId = null, kind = "series"), null, true))
    }

    @Test
    fun aCardShowsTheEpisodeThenTheShowThenThePoster() {
        val stopped = item("tt1:1:2", kind = "series", season = 1, episode = 2)
        assertEquals(CardLook(listOf("scene", "wide", "poster"), "The Second"), cardLook(stopped, meta(videos = listOf(video("tt1:1:1", "first"), video("tt1:1:2", "scene")))))
        assertEquals(listOf("wide", "poster"), cardLook(stopped, meta(videos = listOf(video("tt1:1:2", null)))).pictures)
        assertEquals(CardLook(listOf("wide", "poster"), null), cardLook(item(), meta()))
        assertEquals(listOf("poster"), cardLook(item(), null).pictures)
        assertTrue(cardLook(item(poster = " "), null).pictures.isEmpty())
    }

    @Test
    fun theBigPictureSaysWhatTheCatalogSaysAndTheDetailsTheRest() {
        val row = MetaPreview("tt1", "movie", "Film", null, PosterShape.POSTER, "wide", null, "Short.", "2009", 2009, null, emptyList())
        assertEquals(TopFacts("movie", "tt1", null, "2009", null, emptyList(), null, "Short."), topFacts(row, null))
        assertEquals(TopFacts("movie", "tt1", "logo", "2009", "15 min", listOf("A", "B"), "7.4", "Short."), topFacts(row, meta()))
    }

    @Test
    fun wholeOnesFillALine() {
        // As drawn: 4 cards of 275 and 8 posters of 131 in a window of 1280, 7 and 10 in one of 1920.
        assertEquals(275, cellWidth(1148, 228, 16))
        assertEquals(131, cellWidth(1148, 120, 14))
        assertEquals(241, cellWidth(1788, 228, 16))
        assertEquals(166, cellWidth(1788, 154, 14))
        for (room in 1..2000) {
            val wide = cellWidth(room, 228, 16)
            val count = ((room + 16) / (228 + 16)).coerceAtLeast(1)
            assertTrue(wide >= 1 && wide * count + 16 * (count - 1) <= room, "$room")
        }
    }

    @Test
    fun theKeysStayBelowTheBar() {
        assertEquals(0f, scrollInto(offset = 120f, size = 200f, top = 100f, bottom = 600f))
        assertEquals(-60f, scrollInto(offset = 40f, size = 200f, top = 100f, bottom = 600f))
        assertEquals(50f, scrollInto(offset = 450f, size = 200f, top = 100f, bottom = 600f))
        // Higher than there is room: its upper end is in sight.
        assertEquals(20f, scrollInto(offset = 120f, size = 700f, top = 100f, bottom = 600f))
    }
}
