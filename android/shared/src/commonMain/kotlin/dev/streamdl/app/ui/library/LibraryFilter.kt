package dev.streamdl.app.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The orders of Stremio's library. "Watched" and "Not watched", orders there, are filters here. */
enum class LibrarySort(val label: String) {
    LastWatched("Last watched"),
    Name("A to Z"),
    NameReverse("Z to A"),
    MostWatched("Most watched"),
}

/** What the Library shows of the user's titles. [kind] null: every type. [watched] null: both. */
data class LibraryFilter(val kind: String? = null, val watched: Boolean? = null, val sort: LibrarySort = LibrarySort.LastWatched) {

    /** [items] as the core gives them: the one watched (or added) last first. */
    fun of(items: List<LibraryItem>): List<LibraryItem> {
        val shown = items.filter { (kind == null || it.kind == kind) && (watched == null || (it.timesWatched > 0) == watched) }
        return when (sort) {
            LibrarySort.LastWatched -> shown
            LibrarySort.Name -> shown.sortedBy { it.name.trim().lowercase() }
            LibrarySort.NameReverse -> shown.sortedByDescending { it.name.trim().lowercase() }
            LibrarySort.MostWatched -> shown.sortedByDescending { it.timesWatched }
        }
    }

    /** Without a type the library has no titles of (any more): its chip is gone, too. */
    fun within(kinds: List<String>): LibraryFilter = if (kind == null || kind in kinds) this else copy(kind = null)
}

/** The types in the library: movies and series first, the rest by name. */
fun libraryKinds(items: List<LibraryItem>): List<String> =
    items.map { it.kind }.distinct().sortedWith(compareBy({ listOf("movie", "series").indexOf(it).let { i -> if (i < 0) 9 else i } }, { it }))

/** A type as a chip says it. */
fun kindPlural(kind: String): String = Kinds.label(kind)

/** The filter, remembered on the device. */
class LibraryFilterStore(private val store: KeyValueStore) {
    fun load() = LibraryFilter(
        kind = store.getString("kind"),
        watched = store.getString("watched")?.toBooleanStrictOrNull(),
        sort = LibrarySort.entries.firstOrNull { it.name == store.getString("sort") } ?: LibrarySort.LastWatched,
    )

    fun save(filter: LibraryFilter) {
        store.putString("kind", filter.kind)
        store.putString("watched", filter.watched?.toString())
        store.putString("sort", filter.sort.name)
    }
}

class LibraryFilterViewModel : ViewModel() {
    private val store = LibraryFilterStore(Platform.current.settings("library"))
    private val _filter = MutableStateFlow(store.load())
    val filter: StateFlow<LibraryFilter> = _filter

    fun set(filter: LibraryFilter) {
        _filter.value = filter
        store.save(filter)
    }
}

/** Above the titles: their order at the label, and chips for the type and what was watched. Scrolls edge to edge. */
@Composable
fun LibraryFilterBar(filter: LibraryFilter, kinds: List<String>, onChange: (LibraryFilter) -> Unit) {
    val colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.Amber, selectedLabelColor = Palette.Ink)
    val quiet = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.SlateHigh, selectedLabelColor = Palette.Text, containerColor = Color.Transparent)
    Column {
        SectionLabel("All titles") { SortMenu(filter.sort, onSelect = { onChange(filter.copy(sort = it)) }) }
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (kinds.size > 1) {
                item(key = "all") { FilterChip(selected = filter.kind == null, onClick = { onChange(filter.copy(kind = null)) }, label = { Text("All") }, colors = colors) }
                items(kinds, key = { "k:$it" }) { kind ->
                    FilterChip(selected = filter.kind == kind, onClick = { onChange(filter.copy(kind = kind)) }, label = { Text(kindPlural(kind)) }, colors = colors)
                }
            }
            // Either or none of them: a second tap takes it off.
            for ((label, watched) in listOf("Not watched" to false, "Watched" to true)) {
                item(key = label) {
                    val selected = filter.watched == watched
                    FilterChip(selected = selected, onClick = { onChange(filter.copy(watched = if (selected) null else watched)) }, label = { Text(label) }, colors = quiet)
                }
            }
        }
    }
}

@Composable
private fun SortMenu(sort: LibrarySort, onSelect: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(sort.label, Modifier.semantics { contentDescription = "Order: ${sort.label}" }) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Palette.SlateHigh) {
            LibrarySort.entries.forEach { entry ->
                DropdownMenuItem(
                    text = { Text(entry.label) },
                    trailingIcon = if (entry == sort) ({ Icon(Icons.Rounded.Check, contentDescription = "Chosen", tint = Palette.Amber) }) else null,
                    onClick = {
                        open = false
                        onSelect(entry)
                    },
                )
            }
        }
    }
}
