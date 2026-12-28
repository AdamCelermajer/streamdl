package dev.streamdl.app.ui.search

import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.sideRoom
import dev.streamdl.app.ui.desk.ListWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What was searched for lately (`StreamCore.recentSearches`). The search runs while the user
 * types, so it does not say which words were meant: a search is remembered when one of its
 * results is opened, or with the keyboard's search key.
 */
class RecentSearchesViewModel : ViewModel() {
    private val _searches = MutableStateFlow(emptyList<String>())
    val searches: StateFlow<List<String>> = _searches

    init {
        change { }
    }

    /** Another profile is open. */
    fun reload() = change { }

    fun remember(query: String) {
        val text = query.trim()
        if (text.length >= 2) change { it.rememberSearch(text) }
    }

    /** Null: all of them. */
    fun forget(query: String?) = change { it.forgetSearch(query) }

    private fun change(action: (StreamCore) -> Unit) {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                _searches.value = withContext(ioDispatcher) {
                    action(core)
                    core.recentSearches()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }
}

@Composable
fun RecentSearches(searches: List<String>, onSearch: (String) -> Unit, onForget: (String?) -> Unit) {
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(end = sideRoom(ListWidth) * 2, bottom = 24.dp)) {
        item(key = "label") {
            SectionLabel("Recent") { TextButton(onClick = { onForget(null) }) { Text("Clear all") } }
        }
        items(searches, key = { "s:$it" }) { search ->
            Row(
                Modifier.fillMaxWidth().clickable { onSearch(search) }.heightIn(min = 48.dp).padding(start = PageSide, end = PageSide - 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(20.dp))
                Text(search, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = { onForget(search) }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Remove $search", tint = Palette.TextFaint, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}
