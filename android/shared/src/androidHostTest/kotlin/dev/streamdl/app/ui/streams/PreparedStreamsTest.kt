package dev.streamdl.app.ui.streams

import dev.streamdl.app.PretendCore
import dev.streamdl.app.PretendPlatform
import dev.streamdl.app.aMoment
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.onMain
import dev.streamdl.app.until
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first

/** The streams a title's page asks for before their list is opened ([StreamsViewModel.prepare]). */
class PreparedStreamsTest {
    private var now = 0L
    private val streams by lazy { StreamsViewModel { now } }

    @BeforeTest
    fun start() = PretendCore.begin()

    private fun target(id: String, subtitle: String? = null) = StreamsTarget(
        "Film", subtitle,
        MetaSnapshot(
            metaId = id, kind = "movie", name = "Film", year = null, poster = null, background = null, description = null,
            videoId = id, season = null, episode = null, episodeTitle = null, episodeOverview = null, episodeThumbnail = null,
        ),
    )

    private fun stream(id: String) = StreamItem(
        id = id, name = "1080p", description = null, source = StreamSource.Url("https://a.example/$id.mkv"), filename = null, sizeBytes = null, headers = emptyMap(), bingeGroup = null,
        addonUrl = "a", addonName = "A", kind = "movie", metaId = "m", videoId = "m", playable = true, downloadable = true,
    )

    private suspend fun started(id: Long) = PretendCore.events.emit(CoreEvent.StreamsStarted(id, listOf("A", "B"), listOf("a", "b")))

    private suspend fun answers(id: Long, addon: String, vararg found: String, error: String? = null) =
        PretendCore.events.emit(CoreEvent.StreamsLoaded(id, StreamGroup(addon.uppercase(), addon, found.map(::stream), error, false, found.toList())))

    private suspend fun finished(id: Long) = PretendCore.events.emit(CoreEvent.StreamsFinished(id))

    /** Asks for the streams of [video] ahead; the request's id. */
    private suspend fun prepared(video: String): Long {
        streams.prepare(target(video))
        until { PretendCore.requests(video).isNotEmpty() }
        return PretendCore.requests(video).last()
    }

    /** What a remote that rests on [on] in the list of [target] has asked for. */
    private suspend fun rested(target: StreamsTarget, vararg on: StreamItem): List<String> {
        PretendPlatform.warmed.clear()
        streams.open(target)
        until { PretendCore.requests(target.snapshot.videoId).isNotEmpty() }
        on.forEach(streams::rest)
        return PretendPlatform.warmed.map { it.substringAfterLast('/') }
    }

    @Test
    fun a_film_that_is_ready_is_asked_for_when_the_remote_rests_on_it() = onMain {
        fun named(id: String, name: String) = stream(id).copy(name = name)
        val ready = named("ready", "[TB+] Examplio\n4k")
        // Asked for one of the others the service would begin to fetch it, or a server that allows one connection would be busy.
        assertEquals(
            listOf("ready.mkv", "bolt.mkv"),
            rested(target("r1"), named("fetch", "[TB download] Examplio\n4k"), named("plain", "IPTV\n4K"), ready, ready, named("bolt", "[TB⚡] Other 1080p"), named("wait", "[TB⏳] Other 1080p")),
        )
        assertEquals(listOf("ready.mkv"), rested(target("r2"), ready), "another list")
        assertEquals(3, rested(target("r3"), *Array(6) { named("n$it", "[TB+] Examplio") }).size)
        assertTrue(rested(target("r4").copy(channel = true), ready).isEmpty())
        val torrent = ready.copy(source = StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList()))
        assertTrue(rested(target("r5"), torrent, ready.copy(playable = false)).isEmpty())
    }

    @Test
    fun not_once_more_when_it_was_pressed() = onMain {
        val ready = stream("pressed").copy(name = "[TB+] Examplio")
        streams.open(target("p1"))
        until { PretendCore.requests("p1").isNotEmpty() }
        streams.play(ready)
        streams.playRequests.first()
        aMoment()
        assertEquals(1, PretendPlatform.warmed.size)
        streams.rest(ready)
        assertEquals(1, PretendPlatform.warmed.size)
    }

    /** What the list shows, by addon. */
    private val shown get() = streams.state.value.sections.associate { s -> s.addonUrl to s.streams.map { it.id } }

    @Test
    fun one_request_serves_the_page_and_the_list() = onMain {
        val id = prepared("a1")
        started(id)
        answers(id, "a", "one", "two")
        aMoment()
        assertNull(streams.state.value.target, "nobody opened it")
        assertTrue(streams.state.value.sections.isEmpty())

        val asked = target("a1", subtitle = "2008")
        streams.open(asked)
        // At once, not after a request of its own.
        assertEquals(mapOf("a" to listOf("one", "two"), "b" to emptyList()), shown)
        assertEquals(asked, streams.state.value.target)
        assertTrue(streams.state.value.loading, "one addon is still asked")

        answers(id, "b", "three")
        finished(id)
        until { !streams.state.value.loading }
        assertEquals(listOf("three"), shown["b"])
        assertEquals("three", streams.state.value.keys["three"])
        aMoment()
        // (The test before may only now be stopping its own.)
        assertEquals(listOf("streams $id a1"), PretendCore.asked.filter { it.split(' ').getOrNull(1) == "$id" })
        assertEquals(1, PretendCore.requests("a1").size)
    }

    @Test
    fun the_whole_list_is_there_when_all_have_answered() = onMain {
        val id = prepared("b1")
        started(id)
        answers(id, "a", "one")
        answers(id, "b")
        finished(id)
        aMoment()
        streams.open(target("b1"))
        assertEquals(listOf("one"), shown["a"])
        assertTrue(!streams.state.value.loading)
        assertEquals(1, PretendCore.requests("b1").size)
    }

    @Test
    fun opened_before_the_request_was_sent_it_is_sent_once() = onMain {
        streams.prepare(target("c1"))
        streams.open(target("c1"))
        until { PretendCore.requests("c1").isNotEmpty() }
        aMoment()
        assertEquals(1, PretendCore.requests("c1").size)
        assertTrue(streams.state.value.loading)
    }

    @Test
    fun new_links_are_asked_for_anew() = onMain {
        val id = prepared("d1")
        started(id)
        answers(id, "a", "one")
        streams.open(target("d1"), fresh = true)
        until { PretendCore.requests("d1").size == 2 && "stop $id" in PretendCore.asked }
        assertTrue("forget" in PretendCore.asked)
        assertTrue(shown.isEmpty())
        // The old one is nobody's any more.
        answers(id, "b", "late")
        aMoment()
        assertTrue(shown.isEmpty())
    }

    @Test
    fun with_something_to_say_it_is_asked_for_anew_too() = onMain {
        val id = prepared("e1")
        started(id)
        answers(id, "a", "one")
        streams.open(target("e1"), notice = "It does not play", fresh = false)
        until { PretendCore.requests("e1").size == 2 }
        assertEquals("It does not play", streams.state.value.notice)
    }

    @Test
    fun another_video_ends_the_first() = onMain {
        val id = prepared("f1")
        val other = prepared("f2")
        until { "stop $id" in PretendCore.asked }
        // Asked for twice, it is asked for once.
        streams.prepare(target("f2"))
        aMoment()
        assertEquals(listOf(other), PretendCore.requests("f2"))
        assertTrue("stop $other" !in PretendCore.asked)
    }

    @Test
    fun a_closed_list_ends_what_it_took_over() = onMain {
        val id = prepared("g1")
        streams.open(target("g1"))
        aMoment()
        assertTrue("stop $id" !in PretendCore.asked)
        streams.close()
        until { "stop $id" in PretendCore.asked }
        answers(id, "a", "late")
        aMoment()
        assertNull(streams.state.value.target)
        assertTrue(shown.isEmpty())
    }

    @Test
    fun other_addons_or_another_account_end_it() = onMain {
        for ((i, event) in listOf(CoreEvent.AccountChanged(null), CoreEvent.AddonsChanged, CoreEvent.ProfilesChanged).withIndex()) {
            val id = prepared("h$i")
            started(id)
            answers(id, "a", "one")
            PretendCore.events.emit(event)
            until { "stop $id" in PretendCore.asked }
            streams.open(target("h$i"))
            assertTrue(shown.isEmpty())
            until { PretendCore.requests("h$i").size == 2 }
        }
    }

    @Test
    fun what_found_nothing_or_failed_is_not_shown() = onMain {
        val none = prepared("i1")
        started(none)
        answers(none, "a")
        answers(none, "b")
        finished(none)
        aMoment()
        streams.open(target("i1"))
        assertTrue(streams.state.value.loading)
        until { PretendCore.requests("i1").size == 2 }
    }

    /** The request for some addons alone that the list of [video] made: its id, and their addresses. */
    private suspend fun again(video: String): Pair<Long, String> {
        fun of() = PretendCore.asked.map { it.split(' ', limit = 4) }.filter { it[0] == "again" && it[2] == video }
        until { of().isNotEmpty() }
        return of().single().let { it[1].toLong() to it[3] }
    }

    private fun section(addon: String) = streams.state.value.sections.single { it.addonUrl == addon }

    @Test
    fun only_who_failed_is_asked_again() = onMain {
        val id = prepared("i2")
        started(id)
        answers(id, "a", error = "It did not answer")
        answers(id, "b", "one")
        finished(id)
        aMoment()
        streams.open(target("i2"))
        // At once: what there is, and the other one is loading, without its old error.
        assertEquals(mapOf("a" to emptyList(), "b" to listOf("one")), shown)
        assertTrue(section("a").pending && section("a").error == null && !section("b").pending && streams.state.value.loading)
        val (more, whom) = again("i2")
        assertEquals("[a]", whom)

        PretendCore.events.emit(CoreEvent.StreamsStarted(more, listOf("A"), listOf("a")))
        answers(more, "a", "two")
        finished(more)
        until { !streams.state.value.loading }
        assertEquals(listOf("a" to listOf("two"), "b" to listOf("one")), shown.toList(), "each once, in the order of the addons")
        assertEquals("two", streams.state.value.keys["two"])
        assertEquals("one", streams.state.value.keys["one"])
        assertEquals(1, PretendCore.requests("i2").size)
        assertTrue("forget" !in PretendCore.asked)
    }

    @Test
    fun one_that_fails_again_says_why() = onMain {
        val id = prepared("i3")
        started(id)
        answers(id, "a")
        answers(id, "b", error = "It did not answer")
        finished(id)
        aMoment()
        streams.open(target("i3"))
        // (The other one has answered, with nothing.)
        val (more, whom) = again("i3")
        assertEquals("[b]", whom)
        answers(more, "b", error = "It is offline")
        finished(more)
        until { !streams.state.value.loading }
        assertEquals("It is offline", section("b").error)
        assertEquals(1, PretendCore.requests("i3").size)
    }

    @Test
    fun one_that_failed_is_asked_again_while_others_are_still_asked() = onMain {
        val id = prepared("n1")
        started(id)
        answers(id, "a", error = "It did not answer")
        aMoment()
        streams.open(target("n1"))
        val (more, whom) = again("n1")
        assertEquals("[a]", whom)
        assertTrue(section("a").pending && section("b").pending)
        // Whichever ends first does not end the other.
        answers(id, "b", "one")
        finished(id)
        until { !section("b").pending }
        aMoment()
        assertTrue(section("a").pending && streams.state.value.loading)
        answers(more, "a", "two")
        finished(more)
        until { !streams.state.value.loading }
        assertEquals(mapOf("a" to listOf("two"), "b" to listOf("one")), shown)
        assertTrue(PretendCore.requests("n1").size == 1 && "stop $id" !in PretendCore.asked)
    }

    @Test
    fun one_that_is_asked_again_does_not_end_the_others() = onMain {
        val id = prepared("n2")
        started(id)
        answers(id, "a", error = "It did not answer")
        aMoment()
        streams.open(target("n2"))
        val (more, _) = again("n2")
        answers(more, "a", "two")
        finished(more)
        until { !section("a").pending }
        aMoment()
        assertTrue(section("b").pending && streams.state.value.loading)
        answers(id, "b", "one")
        finished(id)
        until { !streams.state.value.loading }
        assertEquals(mapOf("a" to listOf("two"), "b" to listOf("one")), shown)
    }

    @Test
    fun a_closed_list_ends_both_of_its_requests() = onMain {
        val id = prepared("n3")
        started(id)
        answers(id, "a", error = "It did not answer")
        aMoment()
        streams.open(target("n3"))
        val (more, _) = again("n3")
        streams.close()
        until { "stop $id" in PretendCore.asked && "stop $more" in PretendCore.asked }
        answers(more, "a", "late")
        aMoment()
        assertTrue(shown.isEmpty())
    }

    @Test
    fun with_a_failed_addon_an_old_list_is_asked_for_anew_and_one_over_another_network_too() = onMain {
        for ((i, change) in listOf({ now += 3 * 60_000L }, { PretendPlatform.net++; Unit }).withIndex()) {
            val id = prepared("n4$i")
            started(id)
            answers(id, "a", error = "It did not answer")
            answers(id, "b", "one")
            finished(id)
            aMoment()
            change()
            streams.open(target("n4$i"))
            assertTrue(shown.isEmpty())
            until { PretendCore.requests("n4$i").size == 2 }
            assertTrue(PretendCore.asked.none { it.startsWith("again") })
        }
    }

    /** What was asked over a network without internet hangs for long; over the next one the answers are there soon. */
    @Test
    fun over_another_network_it_is_asked_for_anew() = onMain {
        val id = prepared("o1")
        started(id)
        aMoment()
        PretendPlatform.net++
        streams.open(target("o1"))
        until { PretendCore.requests("o1").size == 2 && "stop $id" in PretendCore.asked }
    }

    @Test
    fun an_old_one_is_not_shown() = onMain {
        val id = prepared("j1")
        started(id)
        answers(id, "a", "one")
        finished(id)
        aMoment()
        now = 3 * 60_000L
        streams.open(target("j1"))
        assertTrue(shown.isEmpty())
        until { PretendCore.requests("j1").size == 2 }
    }

    @Test
    fun a_page_that_is_left_ends_it() = onMain {
        val id = prepared("k1")
        streams.dropPrepared()
        until { "stop $id" in PretendCore.asked }
        // The page is there again.
        streams.prepare(target("k1"))
        until { PretendCore.requests("k1").size == 2 }
    }

    /** The device says that it is online, and nothing gets through: a Wi-Fi without internet. */
    @Test
    fun without_an_answer_nothing_is_said_until_the_list_is_opened() = onMain {
        PretendCore.noAnswer = true
        prepared("l1")
        aMoment()
        assertNull(streams.state.value.target)
        assertNull(streams.state.value.notice)
        // Opened with the connection back, it is asked for anew.
        PretendCore.noAnswer = false
        streams.open(target("l1"))
        assertNull(streams.state.value.notice)
        until { PretendCore.requests("l1").size == 2 }
        assertTrue(streams.state.value.loading)
        // Still none: now it says so, as it always did.
        PretendCore.noAnswer = true
        prepared("l2")
        aMoment()
        streams.open(target("l2"))
        until { streams.state.value.notice != null }
        assertTrue(!streams.state.value.loading)
    }

    /** The connection goes while the addons are asked: what one of them has said is not shown as all there is. */
    @Test
    fun a_connection_that_goes_meanwhile() = onMain {
        val id = prepared("m1")
        started(id)
        answers(id, "a", error = "No connection")
        answers(id, "b", error = "No connection")
        finished(id)
        aMoment()
        assertNull(streams.state.value.notice)
        streams.open(target("m1"))
        until { PretendCore.requests("m1").size == 2 }
        assertTrue(shown.isEmpty() && streams.state.value.loading)
    }
}
