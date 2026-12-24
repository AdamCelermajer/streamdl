package dev.streamdl.app.player

import dev.streamdl.app.bridge.SubtitleTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [SubtitleRequests]: a video's subtitles are asked for once, and again when the answer is old. */
@OptIn(ExperimentalCoroutinesApi::class)
class SubtitleRequestsTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var now = 0L
    private var asked = 0
    private val track = SubtitleTrack("1", "eng", null, "https://subs.example/1.srt", "Subs")

    @Test
    fun askedOnceForAWhile() {
        val requests = SubtitleRequests(scope, clock = { now }) { _, _ ->
            asked++
            listOf(track)
        }
        val first = requests.request("series", "tt1:1:1")
        assertEquals(listOf(track), first.getCompleted())
        now = 5 * 60_000
        assertSame(first, requests.request("series", "tt1:1:1"))
        requests.request("series", "tt1:1:2")
        assertEquals(2, asked)
        now = 11 * 60_000
        requests.request("series", "tt1:1:1")
        assertEquals(3, asked)
    }

    @Test
    fun noAnswerIsAskedForAgainSoon() {
        val requests = SubtitleRequests(scope, clock = { now }) { _, _ ->
            asked++
            error("no connection")
        }
        assertEquals(emptyList(), requests.request("movie", "tt1").getCompleted())
        now = 10_000
        requests.request("movie", "tt1")
        assertEquals(1, asked)
        now = 30_000
        requests.request("movie", "tt1")
        assertEquals(2, asked)
    }

    @Test
    fun aRequestOnItsWayIsShared() {
        val answer = CompletableDeferred<List<SubtitleTrack>>()
        val requests = SubtitleRequests(scope, maxEntries = 2, clock = { now }) { _, _ ->
            asked++
            answer.await()
        }
        val first = requests.request("movie", "tt1")
        now = 60 * 60_000
        assertSame(first, requests.request("movie", "tt1"))
        assertFalse(first.isCompleted)
        answer.complete(listOf(track))
        assertTrue(first.isCompleted)
        // Only the last videos are kept.
        requests.request("movie", "tt2")
        requests.request("movie", "tt3")
        assertEquals(3, asked)
    }
}
