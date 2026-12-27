package dev.streamdl.app.ui.home

import androidx.compose.foundation.background
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.search.inOrder
import dev.streamdl.app.ui.search.withoutDoubles

/**
 * The rows of Home by their place (`HomeRow.index`, `HomeRowLoaded.index`) while a load runs:
 * what was there stays until its place is loaded anew, so the screen is never empty in between.
 * Not thread-safe: use it from one thread (the view model's).
 */
class HomeBoard {
    private val shown = HashMap<Int, CatalogRow>()
    private val loaded = HashSet<Int>()
    private var samePlaces = true
    private var over = false

    val isEmpty: Boolean get() = shown.isEmpty()

    /** The rows in their order, cleaned up as those of a search. */
    val rows: List<CatalogRow> get() = inOrder(shown)

    /** The rows saved at the last load, where nothing newer is there yet; too late when the load is over. */
    fun seed(saved: List<HomeRow>) {
        if (over && !isEmpty) return
        val ids = shown.values.mapTo(HashSet()) { it.id }
        saved.forEach { if (it.index !in shown && it.row.id !in ids) shown[it.index] = withoutDoubles(it.row) }
    }

    /**
     * A load starts. [samePlaces]: false when the installed addons may be others than at the
     * last load (a login, an addon added or removed): a place then says nothing about the row
     * that was there.
     */
    fun begin(samePlaces: Boolean) {
        loaded.clear()
        over = false
        this.samePlaces = samePlaces
    }

    fun put(index: Int, row: CatalogRow) {
        // The same catalog at its old place.
        shown.entries.removeAll { it.key !in loaded && it.value.id == row.id }
        shown[index] = withoutDoubles(row)
        loaded += index
    }

    /**
     * The load is over: of the rows it did not bring, only those stay whose addon could not be
     * asked ([failed]). The others are empty now, or their catalog is gone.
     */
    fun finish(failed: Collection<Int>) {
        over = true
        val kept = if (samePlaces) failed.toSet() else emptySet()
        shown.keys.removeAll { it !in loaded && it !in kept }
    }
}

/**
 * The big picture on top of Home: a title that has a backdrop, as a poster cut to that shape shows
 * next to nothing. It stays the title it is ([current]) for as long as a row has it: it must not
 * change under the user's eyes each time a row arrives. Else the first one of the first row that
 * has such a title.
 *
 * [pictured] (a TV, where it lies across the screen): a film or series with a backdrop out of any row comes
 * first. The row that answers first may be the one of an addon on this device, with channels that have none.
 */
fun featuredOf(rows: List<CatalogRow>, current: MetaPreview?, pictured: Boolean = false): MetaPreview? {
    if (pictured) {
        val wide = rows.asSequence().flatMap { it.items }.filter { !it.background.isNullOrBlank() && !Kinds.isOnAir(it.kind) }
        (wide.firstOrNull { it.id == current?.id && it.kind == current.kind } ?: wide.firstOrNull())?.let { return it }
    }
    val still = current?.let { rows.firstNotNullOfOrNull { row -> row.items.firstOrNull { item -> item.id == it.id && item.kind == it.kind } } }
    if (still != null && !still.background.isNullOrBlank()) return still
    return rows.firstNotNullOfOrNull { row -> row.items.firstOrNull { !it.background.isNullOrBlank() } }
        ?: still ?: rows.firstOrNull()?.items?.firstOrNull()
}
