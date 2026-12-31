package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.SubtitleTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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

    private fun SubtitleRequests.request(kind: String, videoId: String, addon: String = "a", stream: StreamItem? = null) = request(SubtitleQuestion(addon, kind, videoId, stream))

    @Test
    fun askedOnceForAWhile() {
        val requests = SubtitleRequests(scope, clock = { now }) {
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
        val requests = SubtitleRequests(scope, clock = { now }) {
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
        val requests = SubtitleRequests(scope, maxEntries = 2, clock = { now }) {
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

    /** One that answered at once, one that needs its time, and one that has nothing: nobody waits for another. */
    @Test
    fun theAnswersComeOneByOne() {
        val slow = CompletableDeferred<List<SubtitleTrack>>()
        val requests = SubtitleRequests(scope, clock = { now }) {
            asked++
            when (it.addon) {
                "slow" -> slow.await()
                "quick" -> listOf(track)
                else -> emptyList()
            }
        }
        fun ask() = listOf("slow", "nothing", "quick").map { requests.request("movie", "tt1", it) }.asTheyCome()
        val seen = ArrayList<List<SubtitleTrack>>()
        val whole = scope.launch { ask().toList(seen) }
        assertEquals(listOf(listOf(track)), seen.filter { it.isNotEmpty() })
        assertFalse(whole.isCompleted)
        val late = track.copy(id = "2")
        slow.complete(listOf(late))
        assertEquals(listOf(late, track), seen.last())
        assertTrue(whole.isCompleted)
        // Later: they are all there at once, and only the one that had nothing is asked again.
        now = 60_000
        val again = ArrayList<List<SubtitleTrack>>()
        scope.launch { ask().toList(again) }
        assertEquals(listOf(listOf(late, track)), again)
        assertEquals(4, asked)
    }

    @Test
    fun anotherFileIsAnotherQuestion() {
        val requests = SubtitleRequests(scope, clock = { now }) {
            asked++
            listOf(track)
        }
        fun file(name: String?, url: String) = StreamItem(
            id = "s", name = null, description = null, source = StreamSource.Url(url), filename = name, sizeBytes = 1, headers = emptyMap(), bingeGroup = null,
            addonUrl = "", addonName = "", kind = "movie", metaId = "tt1", videoId = "tt1", playable = true, downloadable = true, subtitles = emptyList(),
        )
        for (stream in listOf(null, file("a.mkv", "https://a.example/1"), file("a.mkv", "https://a.example/2"), file("b.mkv", "https://a.example/1"))) requests.request("movie", "tt1", stream = stream)
        assertEquals(3, asked)
    }
}
