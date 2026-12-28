package dev.streamdl.app.ui.home

import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [HomeBoard] (what Home shows while its rows are loaded anew) and [featuredOf]. */
class HomeBoardTest {
    private fun item(id: String, background: String? = null) =
        MetaPreview(id, "movie", id, null, PosterShape.POSTER, background, null, null, null, null, null, emptyList())

    private fun row(id: String, vararg items: String) =
        CatalogRow(id, "Row $id", "Addon", "movie", items.map { item(it) }, null)

    private fun HomeBoard.ids() = rows.map { it.id }

    @Test
    fun savedRowsStayUntilTheirPlaceIsLoaded() {
        val board = HomeBoard()
        board.seed(listOf(HomeRow(0, row("a", "old")), HomeRow(2, row("c", "old"))))
        board.begin(samePlaces = true)
        assertEquals(listOf("a", "c"), board.ids())
        board.put(1, row("b", "new"))
        board.put(0, row("a", "new"))
        assertEquals(listOf("a", "b", "c"), board.ids())
        assertEquals(listOf("new", "new", "old"), board.rows.map { it.items.single().id })
    }

    @Test
    fun afterALoadOnlyFailedPlacesKeepTheirOldRow() {
        val board = HomeBoard()
        board.seed(listOf(HomeRow(0, row("a", "1")), HomeRow(1, row("b", "1")), HomeRow(2, row("c", "1"))))
        board.begin(samePlaces = true)
        board.put(0, row("a", "2"))
        // 1 could not be asked, 2 answered with nothing.
        board.finish(failed = listOf(1))
        assertEquals(listOf("a", "b"), board.ids())
    }

    @Test
    fun withOtherAddonsAnOldPlaceSaysNothing() {
        val board = HomeBoard()
        board.seed(listOf(HomeRow(0, row("a", "1")), HomeRow(1, row("b", "1"))))
        // An addon was put before them: "a" is in place 1 now.
        board.begin(samePlaces = false)
        board.put(1, row("a", "2"))
        assertEquals(listOf("a"), board.ids())
        board.put(0, row("new", "2"))
        assertEquals(listOf("new", "a"), board.ids())
        board.finish(failed = listOf(2))
        assertEquals(listOf("new", "a"), board.ids())
    }

    @Test
    fun aSecondLoadReplacesTheRowsOfTheFirst() {
        val board = HomeBoard()
        assertTrue(board.isEmpty)
        board.begin(samePlaces = true)
        board.put(0, row("a", "1"))
        board.put(1, row("b", "1"))
        board.finish(emptyList())
        // Saved rows are only for an empty board.
        board.seed(listOf(HomeRow(5, row("late", "1"))))
        assertEquals(listOf("a", "b"), board.ids())
        board.begin(samePlaces = true)
        board.put(1, row("b", "2"))
        assertEquals(listOf("a", "b"), board.ids())
        board.finish(emptyList())
        assertEquals(listOf("b"), board.ids())
    }

    @Test
    fun savedRowsThatComeLateFillTheGapsOnly() {
        val board = HomeBoard()
        board.begin(samePlaces = true)
        board.put(1, row("b", "new"))
        board.put(3, row("d", "new", "new"))
        val before = board.rows
        board.seed(listOf(HomeRow(0, row("a", "old")), HomeRow(1, row("b", "old")), HomeRow(2, row("d", "old"))))
        assertEquals(listOf("a", "b", "d"), board.ids())
        // A row that did not change is the same object: the screen skips it.
        assertSame(before[0], board.rows[1])
        assertSame(before[1], board.rows[2])
        assertEquals(1, before[1].items.size)
    }

    @Test
    fun theFeaturedTitleStaysWhileARowHasIt() {
        assertNull(featuredOf(emptyList(), null))
        val rows = listOf(
            CatalogRow("a", "A", "Addon", "movie", listOf(item("plain"), item("wide", background = "x")), null),
            CatalogRow("b", "B", "Addon", "movie", listOf(item("other", background = "x")), null),
        )
        assertEquals("wide", featuredOf(rows, null)?.id)
        assertEquals("other", featuredOf(rows, item("other"))?.id)
        assertEquals("wide", featuredOf(rows, item("gone"))?.id)
    }

    @Test
    fun theFeaturedTitleHasAWidePictureIfAnyHas() {
        val plain = listOf(row("a", "one", "two"))
        assertEquals("one", featuredOf(plain, null)?.id)
        assertEquals("two", featuredOf(plain, item("two"))?.id)
        val more = plain + CatalogRow("b", "B", "Addon", "movie", listOf(item("wide", background = "x")), null)
        assertEquals("wide", featuredOf(more, item("two"))?.id)
    }

    @Test
    fun onATvThePictureOnTopHasAPicture() {
        val channel = item("news", background = "logo").copy(kind = "tv")
        val channels = CatalogRow("iptv", "Channels", "IPTV", "tv", listOf(channel, item("plain")), null)
        val films = CatalogRow("a", "A", "Addon", "movie", listOf(item("other"), item("wide", background = "x"), item("wide 2", background = "y")), null)
        // The channels came first: what they put on top gives way once, then it stays.
        assertEquals("news", featuredOf(listOf(channels), null, pictured = true)?.id)
        assertEquals("wide", featuredOf(listOf(channels, films), channel, pictured = true)?.id)
        assertEquals("wide 2", featuredOf(listOf(channels, films), item("wide 2"), pictured = true)?.id)
        assertEquals("news", featuredOf(listOf(channels, films), null)?.id)
        assertNull(featuredOf(emptyList(), null, pictured = true))
    }
}
