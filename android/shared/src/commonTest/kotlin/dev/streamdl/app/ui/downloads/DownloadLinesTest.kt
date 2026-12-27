package dev.streamdl.app.ui.downloads

import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineSeason
import dev.streamdl.app.bridge.OfflineShow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadLinesTest {
    private fun item(id: String, state: DownloadState = DownloadState.DOWNLOADING, bytes: Long = 0, error: String? = null) = DownloadItem(
        id = id, metaId = "m$id", kind = "movie", videoId = "v$id", title = "Film $id", subtitle = "", poster = null, state = state, downloadedBytes = bytes,
        totalBytes = 100, progress = bytes / 100f, speedBps = bytes, etaSecs = 1, error = error, streamKey = "",
    )

    private fun movie(id: String, at: Long) = OfflineMovie(
        downloadId = id, metaId = "m$id", kind = "movie", videoId = "v$id", name = "Film $id", year = null, posterPath = null, description = null,
        filePath = "/x/$id.mkv", sizeBytes = 10, positionMs = 0, durationMs = 0, watched = false, completedAt = at,
    )

    private fun episode(id: String, number: Int, at: Long) = OfflineEpisode(
        downloadId = id, videoId = "v$id", season = 1, episode = number, title = "Part $number", overview = null, thumbnailPath = null,
        filePath = "/x/$id.mkv", sizeBytes = 5, positionMs = 0, durationMs = 0, watched = false, completedAt = at,
    )

    private val show = OfflineShow(
        metaId = "s", kind = "series", name = "Show", year = null, posterPath = null, description = null, episodeCount = 2, sizeBytes = 10,
        seasons = listOf(OfflineSeason(1, listOf(episode("e1", 1, 5), episode("e2", 2, 30)))),
    )
    private val library = OfflineLibrary(listOf(show), listOf(movie("a", 10), movie("b", 40)))

    @Test
    fun aTickChangesNoLine() {
        assertEquals(runningLines(listOf(item("1", bytes = 10))), runningLines(listOf(item("1", bytes = 60, error = "slow"))))
        assertTrue(runningLines(listOf(item("1"))) != runningLines(listOf(item("1", DownloadState.PAUSED))))
    }

    @Test
    fun theNewestFirstAndEpisodesBelowTheirSeries() {
        assertEquals(listOf("b", "show:s", "a"), readyLines(library, emptyList()).map { it.id })
        assertEquals(listOf("b", "show:s", "e1", "e2", "a"), readyLines(library, listOf("s")).map { it.id })
    }

    @Test
    fun columnsGoInOrder() {
        // A window of 900, 1280 and 1920.
        for (room in listOf(788.dp, 1168.dp, 1808.dp)) assertTrue(columnsFor(room, 1f).let { it.speed > 0.dp && it.left > 0.dp })
        columnsFor(700.dp, 1f).let { assertTrue(it.speed == 0.dp && it.left > 0.dp && it.size > 0.dp) }
        columnsFor(560.dp, 1f).let { assertTrue(it.speed == 0.dp && it.left == 0.dp && it.size > 0.dp) }
        columnsFor(308.dp, 1f).let { assertEquals(it.actions, it.besideTitle) }
        // Larger text needs more room.
        assertEquals(0.dp, columnsFor(788.dp, 1.25f).speed)
    }

    @Test
    fun selecting() {
        val lines = readyLines(library, listOf("s"))
        val selection = Selection()
        selection.start("show:s")
        assertEquals(emptySet(), selection.ids)
        selection.extend("a", lines)
        assertEquals(setOf("show:s", "e1", "e2", "a"), selection.ids)
        // Again from the same place.
        selection.extend("b", lines)
        assertEquals(setOf("b", "show:s"), selection.ids)
        selection.toggle("b")
        selection.toggle("a")
        assertEquals(setOf("show:s", "a"), selection.ids)
        selection.clear()
        assertEquals(emptySet(), selection.ids)
        // The place of before is gone.
        selection.start("gone")
        selection.extend("e2", lines)
        assertEquals(setOf("e2"), selection.ids)
    }

    @Test
    fun removingSeveral() {
        val lines = readyLines(library, listOf("s"))
        // The series holds its episodes already.
        Removal(lines.filter { it.id != "b" }).let {
            assertEquals(setOf("e1", "e2", "a"), it.videos.toSet())
            assertEquals(20, it.bytes)
            assertEquals("Delete 3 videos", it.label)
        }
        val running = runningLines(listOf(item("1"), item("2", DownloadState.FAILED)))
        assertEquals("Cancel 2 downloads", Removal(running).label)
        assertEquals("Delete 1 video and cancel 1 download", Removal(running.take(1) + lines.take(1)).label)
    }

    @Test
    fun whatADownloadWaitsFor() {
        assertEquals("Queued", waitText(DownloadState.QUEUED, null))
        assertEquals("Waiting for Wi-Fi", waitText(DownloadState.QUEUED, "Waiting for Wi-Fi"))
        assertEquals("Paused", waitText(DownloadState.PAUSED, "Waiting for Wi-Fi"))
    }
}
