package dev.streamdl.app.ui.downloads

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
        assertEquals(loadingLines(listOf(item("1", bytes = 10))), loadingLines(listOf(item("1", bytes = 60, error = "slow"))))
        assertTrue(loadingLines(listOf(item("1"))) != loadingLines(listOf(item("1", DownloadState.PAUSED))))
    }

    @Test
    fun theNewestFirstAndEpisodesBelowTheirSeries() {
        assertEquals(listOf("b", "show:s", "a"), readyLines(library, null).map { it.id })
        assertEquals(listOf("b", "show:s", "e1", "e2", "a"), readyLines(library, "s").map { it.id })
    }

    @Test
    fun episodesThatWaitTogetherAreOneLine() {
        fun episode(id: String, name: String, state: DownloadState = DownloadState.QUEUED, bytes: Long = 0, error: String? = null, show: String = "s") =
            item(id, state, bytes, error).copy(metaId = show, kind = "series", title = "Show", subtitle = name)
        val lines = loadingLines(
            listOf(
                episode("1", "S01E04 - Four", DownloadState.DOWNLOADING, 10), episode("2", "S01E05 - Five"), item("f", DownloadState.QUEUED), episode("3", "S01E06 - Six"),
                episode("4", "S01E07 - Seven", error = "Waiting for Wi-Fi"), episode("5", "S02E01 - One"), episode("6", "S01E08 - Eight", bytes = 5), episode("7", "S01E05", show = "t"),
            ),
        )
        assertEquals(listOf(listOf("1"), listOf("2", "3"), listOf("f"), listOf("4"), listOf("5"), listOf("6"), listOf("7")), lines.map { line -> line.items.map { it.id } })
        assertEquals("Five" to "Show, episodes 5 and 6", lines[1].let { it.name to it.which })
        assertEquals("One" to "Show, season 2, episode 1", lines[4].let { it.name to it.which })
        assertEquals("Show" to "Show, episode 5", lines[6].let { it.name to it.which })
        assertEquals("Film f" to "", lines[2].let { it.name to it.which })
        assertEquals("Cancel 3 downloads", Removal(lines.take(2)).label)
        assertEquals("episodes 1 to 3, 7 and 9", episodesNamed(1, listOf(9, 1, 2, 3, 7)))
    }

    @Test
    fun howFarItIs() {
        val item = item("1").copy(downloadedBytes = 3_400_000_000, totalBytes = 4_800_000_000, speedBps = 18_200_000)
        assertEquals("3.4 of 4.8\u00A0GB, 18.2\u00A0MB/s", sizesText(item))
        assertEquals("340\u00A0MB of 4.8\u00A0GB", sizesText(item.copy(downloadedBytes = 340_000_000, speedBps = 0)))
        assertEquals("3.4\u00A0GB", sizesText(item.copy(totalBytes = null, speedBps = 0)))
    }

    @Test
    fun underASeries() {
        assertEquals("2 episodes", underSeries(show, 0))
        assertEquals("2 episodes, 3 on the way", underSeries(show, 3))
    }

    @Test
    fun selecting() {
        val lines = readyLines(library, "s")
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
        val lines = readyLines(library, "s")
        // The series holds its episodes already.
        Removal(lines.filter { it.id != "b" }).let {
            assertEquals(setOf("e1", "e2", "a"), it.videos.toSet())
            assertEquals(20, it.bytes)
            assertEquals("Delete 3 videos", it.label)
        }
        val running = loadingLines(listOf(item("1"), item("2", DownloadState.FAILED)))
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
