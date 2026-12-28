package dev.streamdl.app.ui.tv

import androidx.compose.ui.unit.Density
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Home begins with ([firstPage]): its first title, and the pictures of its first row in the sizes of their tiles. */
class FirstPicturesTest {
    private val screen = Density(2f)

    private fun title(id: String, kind: String = "movie", shape: PosterShape = PosterShape.POSTER, poster: String? = "poster-$id", background: String? = "wide-$id") =
        MetaPreview(id, kind, id, poster, shape, background, null, null, null, null, null, emptyList())

    private fun row(vararg items: MetaPreview) = CatalogRow("row", "Row", "Addon", "movie", items.toList(), null)

    private fun begun(id: String, kind: String = "movie", episode: Int? = null, poster: String? = "poster-$id") = LibraryItem(
        id = id, kind = kind, name = id, poster = poster, posterShape = PosterShape.POSTER, videoId = null, season = episode?.let { 1 }, episode = episode,
        positionMs = 60_000, durationMs = 600_000, progress = 0.1f, lastWatched = null,
    )

    @Test
    fun the_first_title_has_the_screen_and_the_posters_that_are_seen_come_along() {
        val page = firstPage(emptyList(), listOf(row(*Array(20) { title("$it") }), row(title("other"))))
        assertEquals("0", page.front?.id)
        assertEquals("wide-0", page.front?.still)
        assertEquals((0..7).map { listOf("poster-$it") }, page.row.map { it.sources })
        assertEquals(224 to 336, page.row[0].size(screen))
    }

    @Test
    fun what_was_begun_is_the_first_row() {
        val page = firstPage(listOf(begun("a"), begun("tt1", "series", episode = 3), begun("b", poster = null)), listOf(row(title("a"), title("c"))))
        // (The catalog has a still for it.)
        assertEquals("wide-a", page.front?.still)
        assertEquals(listOf("wide-a", "poster-a"), page.row[0].sources)
        assertEquals("https://episodes.metahub.space/tt1/1/3/w780.jpg", page.row[1].sources.first())
        assertTrue(page.row[2].sources.isEmpty())
        assertEquals(448 to 252, page.row[0].size(screen))
        assertEquals(4, firstPage(List(9) { begun("$it") }, emptyList()).row.size)
    }

    @Test
    fun wide_and_square_tiles_have_their_own_sizes() {
        val row = firstPage(emptyList(), listOf(row(title("a", shape = PosterShape.LANDSCAPE), title("b", shape = PosterShape.SQUARE)))).row
        assertEquals(listOf(448 to 252, 304 to 304), row.map { it.size(screen) })
    }

    @Test
    fun logos_and_titles_without_a_poster_are_left_to_their_tiles() {
        val page = firstPage(emptyList(), listOf(row(title("a", kind = "tv"), title("b", poster = null), title("c"))))
        assertEquals("a", page.front?.id)
        assertEquals(listOf(listOf("poster-c")), page.row.map { it.sources })
        assertEquals(1, firstPage(listOf(begun("x", "tv"), begun("y")), emptyList()).row.size)
    }

    @Test
    fun at_the_very_first_start_there_is_nothing() {
        val page = firstPage(emptyList(), emptyList())
        assertNull(page.front)
        assertTrue(page.row.isEmpty())
    }
}
