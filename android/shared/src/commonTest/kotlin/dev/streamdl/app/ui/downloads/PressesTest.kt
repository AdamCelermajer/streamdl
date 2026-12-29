package dev.streamdl.app.ui.downloads

import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PressesTest {
    private fun item(state: DownloadState) = DownloadItem(
        id = "a", metaId = "m", kind = "movie", videoId = "v", title = "Film", subtitle = "", poster = null, state = state, downloadedBytes = 1,
        totalBytes = 100, progress = 0.01f, speedBps = 0, etaSecs = null, error = null, streamKey = "",
    )

    private val running = item(DownloadState.DOWNLOADING)
    private val paused = item(DownloadState.PAUSED)
    private val failed = item(DownloadState.FAILED)

    @Test
    fun aPressPausesWhateverIsUnderWay() {
        listOf(DownloadState.DOWNLOADING, DownloadState.QUEUED, DownloadState.PREPARING).forEach { assertEquals(Press.Pause, Presses().next(item(it))) }
        assertEquals(Press.Resume, Presses().next(paused))
        assertEquals(Press.Retry, Presses().next(failed))
        assertNull(Presses().next(item(DownloadState.COMPLETED)))
    }

    /** The list still says "downloading" at the second press, and at the third. */
    @Test
    fun quickPressesAreCounted() {
        val presses = Presses()
        assertEquals(listOf(Press.Pause, Press.Resume, Press.Pause), List(3) { presses.next(running) })
        // An older list that comes late changes nothing.
        presses.seen(listOf(running))
        assertEquals(Press.Resume, presses.next(running))
        presses.seen(listOf(running))
        assertEquals(Press.Pause, presses.next(running))
        presses.seen(listOf(paused))
        assertEquals(Press.Resume, presses.next(paused))
    }

    @Test
    fun aFailedOneIsTriedAgainOnce() {
        val presses = Presses()
        assertEquals(listOf(Press.Retry, null), List(2) { presses.next(failed) })
        presses.seen(listOf(item(DownloadState.QUEUED)))
        assertEquals(Press.Pause, presses.next(item(DownloadState.QUEUED)))
        // It could not be paused: the next press tries that again.
        presses.forget("a")
        assertEquals(Press.Pause, presses.next(running))
        presses.seen(emptyList())
        assertEquals(Press.Pause, presses.next(running))
    }
}
