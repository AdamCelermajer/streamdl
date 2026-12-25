package dev.streamdl.app.ui.search

import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.common.withAddonOnSharedTitles

/**
 * The rows of a search as they have arrived so far (`SearchRowLoaded.index` -> row), in the
 * order to show them: by index (addon order), never by arrival, so a row that comes late is
 * put in its place and the others do not move. Items and rows that came twice are dropped;
 * rows that share a title get their addon's name.
 */
fun searchRows(arrived: Map<Int, CatalogRow>): List<CatalogRow> = inOrder(arrived.mapValues { (_, row) -> withoutDoubles(row) })

/** What [searchRows] does to one row: once, when it arrives. */
internal fun withoutDoubles(row: CatalogRow): CatalogRow {
    val items = row.items.distinctBy { it.id }
    return if (items.size == row.items.size) row else row.copy(items = items)
}

/** The rest of [searchRows]. A row that was there before is the same object again: the screen has nothing to do for it. */
internal fun inOrder(rows: Map<Int, CatalogRow>): List<CatalogRow> =
    rows.entries.sortedBy { it.key }
        .map { it.value }
        .filter { it.items.isNotEmpty() }
        .distinctBy { it.id }
        .withAddonOnSharedTitles()

/**
 * The results of the last [maxEntries] searches, each kept for [ttlMs]: going back to a query
 * (deleting a letter, typing it again) shows its rows at once. In memory only. Not thread-safe:
 * use it from one thread (the view model's).
 */
class SearchCache(
    private val maxEntries: Int = 20,
    private val ttlMs: Long = 5 * 60_000L,
    private val clock: () -> Long = ::monotonicMillis,
) {
    private class Entry(val rows: List<CatalogRow>, val at: Long)

    /** Oldest use first. */
    private val entries = LinkedHashMap<String, Entry>()

    fun get(query: String): List<CatalogRow>? {
        val entry = entries.remove(query) ?: return null
        if (clock() - entry.at > ttlMs) return null
        entries[query] = entry // now the most recently used
        return entry.rows
    }

    fun put(query: String, rows: List<CatalogRow>) {
        entries.remove(query)
        entries[query] = Entry(rows, clock())
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}
