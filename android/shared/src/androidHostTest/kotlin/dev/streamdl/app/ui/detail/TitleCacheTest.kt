package dev.streamdl.app.ui.detail

import dev.streamdl.app.PretendCore
import dev.streamdl.app.PretendPlatform
import dev.streamdl.app.aMoment
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.onMain
import dev.streamdl.app.until
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred

/** The details of the title the remote rests on ([TitleCache.askSoon]). */
class TitleCacheTest {
    @BeforeTest
    fun start() {
        PretendCore.begin()
        onMain { TitleCache.clear() }
    }

    private fun details(id: String, name: String = id) = MetaDetail(
        id = id, kind = "movie", name = name, poster = null, background = null, logo = null, description = null, releaseInfo = null, year = null, runtime = null,
        imdbRating = null, genres = emptyList(), cast = emptyList(), directors = emptyList(), videos = emptyList(), defaultVideoId = null, inLibrary = false, watched = false,
        resumeVideoId = null, resumePositionMs = 0,
    )

    private fun about(id: String) = PretendCore.asked.filter { it.endsWith(" $id") }

    @Test
    fun they_are_there_when_it_is_opened_and_asked_for_once() = onMain {
        PretendCore.ahead["a"] = CompletableDeferred(details("a"))
        TitleCache.askSoon("movie", "a")
        until { TitleCache.details("movie", "a") != null }
        TitleCache.askSoon("movie", "a")
        aMoment()
        assertEquals(listOf("ahead a"), about("a"))
    }

    @Test
    fun the_next_title_ends_the_question_for_this_one() = onMain {
        TitleCache.askSoon("movie", "b1")
        until { "ahead b1" in PretendCore.asked }
        TitleCache.askSoon("movie", "b2")
        until { "left b1" in PretendCore.asked && "ahead b2" in PretendCore.asked }
        PretendCore.ahead.getValue("b2").complete(details("b2"))
        until { TitleCache.details("movie", "b2") != null }
        assertNull(TitleCache.details("movie", "b1"))
    }

    @Test
    fun what_its_page_knows_by_then_is_newer() = onMain {
        TitleCache.askSoon("movie", "c")
        until { "ahead c" in PretendCore.asked }
        TitleCache.loaded("movie", "c", details("c", "of the page"))
        PretendCore.ahead.getValue("c").complete(details("c", "ahead"))
        aMoment()
        assertEquals("of the page", TitleCache.details("movie", "c")?.name)
    }

    @Test
    fun another_account_ends_it() = onMain {
        TitleCache.askSoon("movie", "d")
        until { "ahead d" in PretendCore.asked }
        TitleCache.clear()
        until { "left d" in PretendCore.asked }
        assertNull(TitleCache.details("movie", "d"))
    }

    @Test
    fun not_without_a_connection_and_a_failure_is_forgotten() = onMain {
        PretendPlatform.online = false
        TitleCache.askSoon("movie", "e")
        aMoment()
        assertTrue(about("e").isEmpty())

        PretendPlatform.online = true
        PretendCore.ahead["e"] = CompletableDeferred<MetaDetail>().apply { completeExceptionally(IllegalStateException("gone")) }
        TitleCache.askSoon("movie", "e")
        until { about("e").isNotEmpty() }
        aMoment()
        assertNull(TitleCache.details("movie", "e"))
        // The next one is asked for all the same.
        PretendCore.ahead["e2"] = CompletableDeferred(details("e2"))
        TitleCache.askSoon("movie", "e2")
        until { TitleCache.details("movie", "e2") != null }
    }

    @Test
    fun forty_titles_are_kept() = onMain {
        for (i in 0..40) TitleCache.loaded("movie", "f$i", details("f$i"))
        assertNull(TitleCache.details("movie", "f0"))
        assertNotNull(TitleCache.details("movie", "f1"))
        assertNotNull(TitleCache.details("movie", "f40"))
    }
}
