package dev.streamdl.app.ui.detail

import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineSeason
import dev.streamdl.app.bridge.OfflineShow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [savedDetailOf]: a downloaded title's page when the addons cannot be asked. */
class SavedDetailTest {
    private fun episode(season: Int, episode: Int, position: Long = 0, watched: Boolean = false) = OfflineEpisode(
        downloadId = "d$season$episode", videoId = "tt1:$season:$episode", season = season, episode = episode, title = "Episode $episode",
        overview = null, thumbnailPath = "/files/thumb$episode.jpg", filePath = "/files/S${season}E$episode.mkv", sizeBytes = 1,
        positionMs = position, durationMs = 1_000, watched = watched, completedAt = 0,
    )

    private val library = OfflineLibrary(
        shows = listOf(
            OfflineShow(
                metaId = "tt1", kind = "series", name = "A show", year = 1950, posterPath = "/files/poster.jpg", description = "About it",
                episodeCount = 3, sizeBytes = 3,
                seasons = listOf(OfflineSeason(0, listOf(episode(0, 1))), OfflineSeason(2, listOf(episode(2, 1, position = 250))), OfflineSeason(1, listOf(episode(1, 5, watched = true)))),
            ),
        ),
        movies = listOf(
            OfflineMovie(
                downloadId = "m", metaId = "tt2", kind = "movie", videoId = "tt2", name = "A film", year = 1940, posterPath = "/files/film.jpg",
                description = "Film", filePath = "/files/film.mp4", sizeBytes = 1, positionMs = 0, durationMs = 0, watched = false, completedAt = 0,
            ),
        ),
    )

    @Test
    fun aMovieIsPlayableByItsVideo() {
        val meta = savedDetailOf(library, "tt2")!!
        assertEquals("A film", meta.name)
        assertEquals("tt2", meta.defaultVideoId)
        assertEquals("/files/film.jpg", meta.poster)
        assertEquals("1940", meta.releaseInfo)
        assertTrue(meta.videos.isEmpty())
    }

    @Test
    fun aShowListsItsDownloadedEpisodesInOrderWithSpecialsLast() {
        val meta = savedDetailOf(library, "tt1")!!
        assertNull(meta.defaultVideoId)
        assertEquals(listOf("tt1:1:5", "tt1:2:1", "tt1:0:1"), meta.videos.map { it.id })
        assertEquals(0.25f, meta.videos[1].progress)
        assertTrue(meta.videos[0].watched)
        assertEquals("/files/thumb5.jpg", meta.videos[0].thumbnail)
    }

    @Test
    fun nothingDownloadedGivesNothing() {
        assertNull(savedDetailOf(library, "tt3"))
    }
}
