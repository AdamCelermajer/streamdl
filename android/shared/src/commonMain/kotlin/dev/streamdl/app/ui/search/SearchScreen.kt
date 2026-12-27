package dev.streamdl.app.ui.search

import dev.streamdl.app.ui.common.picturesAhead
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.posterWidth
import dev.streamdl.app.ui.desk.rowWidth
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.ButtonSide
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.PageTop
import dev.streamdl.app.ui.common.PosterCard
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.Titled
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.tv.TvSearch
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SearchState(
    val query: String = "",
    /** Addons are still answering for the newest query (a small spinner in the search field). */
    val loading: Boolean = false,
    val searched: Boolean = false,
    /**
     * The rows shown. While a new query loads, those of the previous one stay until the new
     * one's first row arrives (no blank screen between two queries).
     */
    val rows: List<CatalogRow> = emptyList(),
    /** The query [rows] (or "No results") are for. */
    val resultQuery: String = "",
    val error: String? = null,
)

/**
 * Search as you type: [DEBOUNCE_MS] after the last key, every addon is asked
 * (`requestSearch`); each catalog's row is shown as soon as its addon answers, in addon order.
 * A newer query cancels the older request. Finished results are kept in a small [SearchCache].
 */
class SearchViewModel : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state

    /** Completed once the event collector is subscribed: events are not replayed. */
    private val ready = CompletableDeferred<StreamCore>()
    private val cache = SearchCache()
    private var debounce: Job? = null

    @Volatile
    private var currentId = 0L
    /** The query of [currentId] (or the one waiting for the debounce). */
    private var currentQuery = ""
    /** Rows of [currentId] so far, by index. Touched on the main thread only. */
    private val arrived = HashMap<Int, CatalogRow>()

    init {
        viewModelScope.launch {
            val core = try {
                CoreProvider.await()
            } catch (t: Throwable) {
                ready.completeExceptionally(t)
                return@launch
            }
            core.events.onSubscription { ready.complete(core) }.collect { onEvent(it) }
        }
    }

    private fun onEvent(event: CoreEvent) {
        when (event) {
            is CoreEvent.SearchRowLoaded -> if (event.requestId == currentId) {
                arrived[event.index] = withoutDoubles(event.row)
                val rows = inOrder(arrived)
                _state.update { it.copy(rows = rows, resultQuery = currentQuery, searched = true, error = null) }
            }
            is CoreEvent.SearchFinished -> if (event.requestId == currentId) {
                currentId = 0
                val rows = inOrder(arrived)
                if (event.error == null) cache.put(currentQuery, rows)
                _state.update {
                    it.copy(
                        loading = false, searched = true, rows = rows, resultQuery = currentQuery,
                        error = if (rows.isEmpty()) event.error else null,
                    )
                }
            }
            else -> Unit
        }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        val text = query.trim()
        val s = _state.value
        // Same words (a space typed): what is shown or on its way stays.
        if (text == currentQuery && s.error == null && (currentId != 0L || debounce?.isActive == true || s.resultQuery == text)) return
        stopRequest()
        currentQuery = text
        if (text.length < 2) {
            _state.update { it.copy(loading = false, searched = false, rows = emptyList(), resultQuery = "", error = null) }
            return
        }
        cache.get(text)?.let { rows ->
            _state.update { it.copy(loading = false, searched = true, rows = rows, resultQuery = text, error = null) }
            return
        }
        ask(text, DEBOUNCE_MS)
    }

    /** The search key: there is nothing more to wait for. */
    fun searchNow() {
        if (debounce?.isActive != true || currentId != 0L) return
        debounce?.cancel()
        ask(currentQuery, 0)
    }

    private fun ask(text: String, waitMs: Long) {
        debounce = viewModelScope.launch {
            delay(waitMs) // for the user to stop typing
            try {
                val core = ready.await()
                val id = newRequestId()
                currentId = id
                arrived.clear()
                // The rows shown stay until the first new one arrives.
                _state.update { it.copy(loading = true, error = null) }
                withContext(ioDispatcher) { core.requestSearch(id, text) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                currentId = 0
                _state.update { it.copy(loading = false, searched = true, rows = emptyList(), resultQuery = text, error = t.userMessage()) }
            }
        }
    }

    private fun stopRequest() {
        debounce?.cancel()
        debounce = null
        val id = currentId
        currentId = 0
        if (id != 0L && ready.isCompleted) {
            // Not on viewModelScope: must also run when the ViewModel is being cleared.
            CoroutineScope(ioDispatcher).launch {
                runCatching { ready.await().cancelSearch(id) }
            }
        }
    }

    override fun onCleared() {
        stopRequest()
    }

    private companion object {
        const val DEBOUNCE_MS = 250L
    }
}

@Composable
fun SearchScreen(
    onOpen: (kind: String, id: String) -> Unit, onBack: () -> Unit, vm: SearchViewModel = viewModel { SearchViewModel() },
    recentVm: RecentSearchesViewModel = viewModel { RecentSearchesViewModel() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by recentVm.searches.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    // The words of a stremio:// link.
    val linked by AppLinks.search.collectAsStateWithLifecycle()
    LaunchedEffect(linked) {
        linked?.let {
            AppLinks.search.value = null
            vm.setQuery(it)
        }
    }
    if (LocalDesk.current != null) {
        // The field is in the bar at the top, on every page.
        DeskSearch(
            state, recent, onForget = recentVm::forget, onAgain = { vm.setQuery(state.query) },
            onSearch = {
                recentVm.remember(it)
                vm.setQuery(it)
            },
            onOpen = {
                TitleCache.tapped(it)
                recentVm.remember(state.resultQuery)
                onOpen(it.kind, it.id)
            },
        )
        return
    }
    LaunchedEffect(Unit) { if (state.query.isEmpty() && linked.isNullOrEmpty()) runCatching { focus.requestFocus() } }

    if (onTv) return TvSearch(
        state, recent, focus, vm::setQuery,
        onDone = {
            vm.searchNow()
            recentVm.remember(state.query)
        },
        onRetry = { vm.setQuery(state.query) },
        onOpen = { kind, id ->
            recentVm.remember(state.resultQuery)
            onOpen(kind, id)
        },
        onRecent = {
            recentVm.remember(it)
            vm.setQuery(it)
        },
        onForget = recentVm::forget,
    )
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = ButtonSide, end = PageSide - 4.dp, top = PageTop, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::setQuery,
                placeholder = { Text("Movies, shows...") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Addons still answering: the rows below can still grow.
                        if (state.loading && state.rows.isNotEmpty()) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        }
                        if (state.query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Rounded.Close, contentDescription = "Clear") }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    vm.searchNow()
                    recentVm.remember(state.query)
                    focusManager.clearFocus()
                }),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
        }
        when {
            state.rows.isNotEmpty() -> {
                // A new query starts at the top; rows of the same query come in place. What both have stays as it is.
                val list = rememberLazyListState()
                // (Not when the page is come back to: it is where it was left.)
                var listed by rememberSaveable { mutableStateOf<String?>(null) }
                LaunchedEffect(state.resultQuery) {
                    if (listed != state.resultQuery) list.scrollToItem(0)
                    listed = state.resultQuery
                }
                val remote = rememberRemotePlace()
                val posters = posterWidth()
                val wides = rowWidth(200.dp)
                FromTop { LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(bottom = 24.dp), cacheWindow = picturesAhead(list)) {
                    items(state.rows, key = { it.id }, contentType = { "row" }) { row ->
                        Titled {
                            SectionLabel(row.title)
                            SideRow(pictures = if (row.items.firstOrNull()?.posterShape == PosterShape.LANDSCAPE) wides * 9 / 16 else posters * 1.5f) {
                                items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
                                    PosterCard(item, width = if (item.posterShape == PosterShape.LANDSCAPE) wides else posters, onClick = {
                                        TitleCache.tapped(item)
                                        recentVm.remember(state.resultQuery)
                                        onOpen(item.kind, item.id)
                                    }, modifier = Modifier.remotePlace(remote, "${row.id}:${item.id}"))
                                }
                            }
                        }
                    }
                } }
            }
            state.loading -> LoadingBox()
            state.error != null -> MessageBox(Icons.Rounded.CloudOff, "Search failed", detail = state.error, actionLabel = "Try again", onAction = { vm.setQuery(state.query) })
            state.searched -> MessageBox(Icons.Rounded.Search, "No results", detail = "Nothing matches \"${state.resultQuery}\" in your addons.")
            recent.isNotEmpty() -> RecentSearches(recent, onForget = recentVm::forget, onSearch = {
                recentVm.remember(it)
                focusManager.clearFocus()
                vm.setQuery(it)
            })
            else -> MessageBox(Icons.Rounded.Search, "Search movies and series")
        }
    }
}
