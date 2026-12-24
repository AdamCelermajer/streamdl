package dev.streamdl.app.ui.search

import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** [searchRows] (order and clean-up of the rows as they arrive) and [SearchCache]. */
class SearchResultsTest {
    private fun item(id: String) = MetaPreview(id, "movie", id, null, PosterShape.POSTER, null, null, null, null, null, null, emptyList())

    private fun row(id: String, title: String = "Movies", addon: String = "Addon $id", items: List<String> = listOf("tt$id")) =
        CatalogRow(id, title, addon, "movie", items.map(::item), null)

    @Test
    fun rowsAreInAddonOrderNotArrivalOrder() {
        val arrived = LinkedHashMap<Int, CatalogRow>()
        arrived[4] = row("d", title = "Series")
        assertEquals(listOf("d"), searchRows(arrived).map { it.id })
        arrived[1] = row("b", title = "Channels")
        arrived[0] = row("a", title = "Other")
        // Later rows go in their place; the ones already there keep their order.
        assertEquals(listOf("a", "b", "d"), searchRows(arrived).map { it.id })
    }

    @Test
    fun duplicatesAndEmptyRowsAreDroppedAndSharedTitlesNamed() {
        val arrived = mapOf(
            0 to row("a", addon = "Cinemeta", items = listOf("tt1", "tt1", "tt2")),
            1 to row("empty", items = emptyList()),
            2 to row("a", addon = "Cinemeta"),
            3 to row("c", addon = "Other"),
        )
        val rows = searchRows(arrived)
        assertEquals(listOf("a", "c"), rows.map { it.id })
        assertEquals(listOf("tt1", "tt2"), rows[0].items.map { it.id })
        assertEquals(listOf("Movies  ·  Cinemeta", "Movies  ·  Other"), rows.map { it.title })
    }

    @Test
    fun cacheKeepsRecentQueriesForAWhile() {
        var now = 0L
        val cache = SearchCache(maxEntries = 2, ttlMs = 1_000, clock = { now })
        cache.put("charade", listOf(row("a")))
        assertEquals(listOf("a"), cache.get("charade")?.map { it.id })
        assertNull(cache.get("Charade"))
        now = 1_001
        assertNull(cache.get("charade"), "kept too long")
        assertNull(cache.get("charade"))
    }

    @Test
    fun cacheDropsTheLeastRecentlyUsed() {
        val cache = SearchCache(maxEntries = 2, ttlMs = 60_000, clock = { 0L })
        cache.put("one", emptyList())
        cache.put("two", emptyList())
        cache.get("one") // used: now "two" is the oldest
        cache.put("three", emptyList())
        assertNull(cache.get("two"))
        assertEquals(emptyList(), cache.get("one"))
        assertEquals(emptyList(), cache.get("three"))
    }
}
