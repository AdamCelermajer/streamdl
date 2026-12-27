package dev.streamdl.app.ui.discover

import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.posterCells
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.BlankPoster
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.player.amberChip
import androidx.compose.runtime.State
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import dev.streamdl.app.ui.common.retryOnReconnect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.streamdl.app.ui.common.windowDp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverCatalog
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PosterTile
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun DiscoverCatalog.key() = "$addonUrl|$catalogId|$kind"

/**
 * What the chip of each catalog says, by [key]. `DiscoverCatalog.name` is meant to be ready to
 * show, but a catalog without a name of its own can still arrive as its raw id
 * ("publicdomainmovies"). Then the addon's name stands in, as on Home ("Public Domain Movies"),
 * unless that would give two chips the same text.
 */
internal fun chipLabels(catalogs: List<DiscoverCatalog>): Map<String, String> {
    val labels = catalogs.associate { c ->
        c.key() to if (c.name.isBlank() || c.name == c.catalogId) c.addonName.ifBlank { c.name } else c.name
    }
    val uses = labels.values.groupingBy { it }.eachCount()
    return catalogs.associate { c ->
        val label = labels.getValue(c.key())
        c.key() to if ((uses[label] ?: 0) > 1 && c.name.isNotBlank()) c.name else label
    }
}

data class DiscoverState(
    val ready: Boolean = false,
    val catalogs: List<DiscoverCatalog> = emptyList(),
    val kinds: List<String> = emptyList(),
    val kind: String? = null,
    val catalog: DiscoverCatalog? = null,
    val genre: String? = null,
    val items: List<MetaPreview> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val nextSkip: Int = 0,
    val error: String? = null,
) {
    val catalogsOfKind: List<DiscoverCatalog> get() = catalogs.filter { it.kind == kind }
}

class DiscoverViewModel : ViewModel() {
    private val _state = MutableStateFlow(DiscoverState())
    val state: StateFlow<DiscoverState> = _state
    private var pageJob: Job? = null
    private var pending: DiscoverQuery? = null

    init {
        loadCatalogs()
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            core.events.collect { event ->
                if (event is CoreEvent.AddonsChanged || event is CoreEvent.AccountChanged) loadCatalogs()
            }
        }
    }

    fun loadCatalogs() {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                val catalogs = withContext(ioDispatcher) { core.discoverCatalogs().distinctBy { it.key() } }
                val kinds = catalogs.map { it.kind }.distinct()
                val old = _state.value
                _state.update { it.copy(ready = true, catalogs = catalogs, kinds = kinds, error = null) }
                val wanted = pending
                pending = null
                when {
                    wanted != null -> apply(wanted)
                    old.catalog != null && catalogs.any { it.key() == old.catalog.key() } -> if (old.items.isEmpty()) loadPage(reset = true)
                    else -> catalogs.firstOrNull()?.let(::selectCatalog) ?: _state.update { it.copy(kind = null, catalog = null, items = emptyList(), hasMore = false) }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(ready = true, error = t.userMessage()) }
            }
        }
    }

    /** Opens the catalog of a Home row ("See all"). */
    fun apply(query: DiscoverQuery) {
        val s = _state.value
        if (!s.ready) {
            pending = query
            return
        }
        val catalog = s.catalogs.firstOrNull { it.addonUrl == query.addonUrl && it.catalogId == query.catalogId && it.kind == query.kind }
        if (catalog == null) {
            // Not a discoverable catalog: still show it, without filter chips for it.
            _state.update { it.copy(kind = query.kind, catalog = DiscoverCatalog(query.addonUrl, "", query.catalogId, query.kind, query.catalogId, emptyList(), false), genre = query.genre) }
            loadPage(reset = true)
        } else {
            selectCatalog(catalog, query.genre)
        }
    }

    fun selectKind(kind: String) {
        if (kind == _state.value.kind) return
        _state.value.catalogs.firstOrNull { it.kind == kind }?.let(::selectCatalog)
    }

    fun selectCatalog(catalog: DiscoverCatalog) = selectCatalog(catalog, null)

    private fun selectCatalog(catalog: DiscoverCatalog, genre: String?) {
        val chosen = genre?.takeIf { it in catalog.genres } ?: if (catalog.genreRequired) catalog.genres.firstOrNull() else null
        _state.update { it.copy(kind = catalog.kind, catalog = catalog, genre = chosen) }
        loadPage(reset = true)
    }

    fun selectGenre(genre: String) {
        val s = _state.value
        showGenre(if (s.genre == genre && s.catalog?.genreRequired != true) null else genre)
    }

    /** Null: all of them. */
    fun showGenre(genre: String?) {
        val s = _state.value
        if (s.catalog == null || genre == s.genre) return
        _state.update { it.copy(genre = genre) }
        loadPage(reset = true)
    }

    /** Asks for all of it again. */
    fun reload() {
        if (_state.value.catalog == null) loadCatalogs() else loadPage(reset = true)
    }

    fun retry() {
        if (_state.value.catalog == null) loadCatalogs() else loadPage(reset = _state.value.items.isEmpty())
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.loadingMore || !s.hasMore) return
        loadPage(reset = false)
    }

    private fun loadPage(reset: Boolean) {
        val s = _state.value
        val catalog = s.catalog ?: return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _state.update {
                if (reset) it.copy(loading = true, loadingMore = false, items = emptyList(), hasMore = false, nextSkip = 0, error = null)
                else it.copy(loadingMore = true, error = null)
            }
            try {
                val core = CoreProvider.await()
                val skip = if (reset) 0 else s.nextSkip
                val page = core.discover(DiscoverQuery(catalog.addonUrl, catalog.catalogId, catalog.kind, s.genre, skip))
                _state.update {
                    val merged = withIds(if (reset) emptyList() else it.items, page.items)
                    // A page that adds nothing new would make the grid ask for it forever.
                    val grew = merged.size > (if (reset) 0 else it.items.size)
                    it.copy(loading = false, loadingMore = false, items = merged, hasMore = page.hasMore && grew, nextSkip = page.nextSkip)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(loading = false, loadingMore = false, hasMore = false, error = t.userMessage()) }
            }
        }
    }

    private fun withIds(old: List<MetaPreview>, new: List<MetaPreview>): List<MetaPreview> = (old + new).distinctBy { it.id }
}

@Composable
fun DiscoverScreen(
    app: AppViewModel,
    onOpen: (kind: String, id: String) -> Unit,
    onSearch: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    vm: DiscoverViewModel = viewModel { DiscoverViewModel() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by app.pendingDiscover.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        pending?.let {
            app.pendingDiscover.value = null
            vm.apply(it)
        }
    }

    val gridState = rememberLazyGridState()
    // A tap on the Discover tab while Discover is shown: back to the top (and to the filters).
    LaunchedEffect(gridState) {
        app.tabReselected.collect { if (it == Routes.DISCOVER) gridState.animateScrollToItem(0) }
    }
    // The filters stay above the grid, so they are at hand after any amount of paging. Not on a
    // low window (a phone on its side): three rows of chips would leave too little of the grid,
    // there they scroll away with it as the first item.
    val pinned = windowDp().height >= 480

    // A failed catalog loads again by itself when the connection is there: when it comes back,
    // and when the tab is opened again with a connection.
    val online by app.online.collectAsStateWithLifecycle()
    val reconnecting = retryOnReconnect(
        online = online,
        failed = state.error != null && (state.catalog == null || state.items.isEmpty()),
        busy = state.loading || !state.ready,
        retry = vm::retry,
    )

    OnDeskKey(DeskKeys.refresh) { vm.reload() }
    val asking = state.loading || (state.items.isEmpty() && state.error != null && reconnecting)
    val light = rememberPulse(moving = asking || !state.ready)
    // Another catalog: from its top, also when the last one was scrolled far down.
    LaunchedEffect(gridState, state.loading) { if (state.loading) gridState.scrollToItem(0) }
    // The next page is asked for two rows before the end of what is here.
    LaunchedEffect(state.nextSkip, state.items.size, state.hasMore) {
        if (!state.hasMore) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) + 2 * it.maxSpan >= state.items.size } }.first { it }
        vm.loadMore()
    }
    if (LocalDesk.current != null) return DeskDiscover(app, state, vm, gridState, asking, reconnecting, light, onOpen, onOpenDownloads)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Discover") {
            IconButton(onClick = onSearch) { Icon(Icons.Rounded.Search, contentDescription = "Search") }
        }
        if (pinned && state.ready && state.catalog != null) {
            Filters(state, vm, PaddingValues(horizontal = 20.dp), Modifier.padding(bottom = 8.dp))
        }
        when {
            !state.ready || (state.catalog == null && state.error != null && reconnecting) -> BlankCatalog(light)
            state.catalog == null && state.error != null -> MessageBox(Icons.Rounded.CloudOff, "Could not load the catalogs", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
            state.catalog == null -> MessageBox(Icons.Rounded.Extension, "No catalogs", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
            else -> LazyVerticalGrid(
                columns = posterCells(),
                modifier = Modifier.fillMaxSize().scrolls(gridState),
                state = gridState,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!pinned) {
                    item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
                        Filters(state, vm, PaddingValues(0.dp))
                    }
                }
                when {
                    asking -> {
                        items(BLANKS, key = { "blank:$it" }, contentType = { "blank" }) { i -> Column(Modifier.pulse(light).then(if (i == 0) Modifier.loading() else Modifier)) { BlankPoster() } }
                    }
                    state.items.isEmpty() && state.error != null -> item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                        // Under the filters: compact, so "Try again" is on screen also on a phone on its side.
                        MessageBox(Icons.Rounded.CloudOff, "Could not load this catalog", detail = state.error, actionLabel = "Try again", onAction = vm::retry, compact = true)
                    }
                    state.items.isEmpty() -> item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        MessageBox(Icons.Rounded.Extension, "Nothing here", compact = true)
                    }
                    else -> {
                        items(state.items, key = { it.id }, contentType = { "poster" }) { item ->
                            val asFile = remember(item.poster, item.name, item.kind) { item.showsAsText() }
                            PosterTile(item.poster, item.name, item.posterShape, onClick = {
                                TitleCache.tapped(item)
                                onOpen(item.kind, item.id)
                            }, year = item.year, asFile = asFile, kind = item.kind)
                        }
                        if (state.hasMore || state.loadingMore) {
                            item(key = "more", span = { GridItemSpan(maxLineSpan) }, contentType = "more") {
                                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                                }
                            }
                        } else if (state.error != null) {
                            // The next page failed: say so and let the user ask again.
                            item(key = "moreError", span = { GridItemSpan(maxLineSpan) }, contentType = "moreError") {
                                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(state.error.orEmpty(), color = Palette.Rose, style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = vm::retry) { Text("Try again") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val BLANKS = 30

/** The page before its catalogs are known. */
@Composable
private fun BlankCatalog(light: State<Float>) {
    Column(Modifier.fillMaxSize().pulse(light).loading()) {
        repeat(2) { row ->
            Row(Modifier.fillMaxWidth().padding(start = 20.dp).height(50.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                (if (row == 0) listOf(72, 72) else listOf(92, 76, 104)).forEach { Blank(Modifier.size(it.dp, 32.dp)) }
            }
        }
        LazyVerticalGrid(
            columns = posterCells(), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp), userScrollEnabled = false,
        ) {
            items(BLANKS) { Column { BlankPoster() } }
        }
    }
}

/** The type, catalog and genre chips. [rowPadding]: the room at the ends of each row of chips. */
@Composable
private fun Filters(state: DiscoverState, vm: DiscoverViewModel, rowPadding: PaddingValues, modifier: Modifier = Modifier) {
    val colors = amberChip()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (state.kinds.size > 1) {
            SideRow(contentPadding = rowPadding, spacing = 8.dp) {
                items(state.kinds, key = { it }) { kind ->
                    FilterChip(selected = kind == state.kind, onClick = { vm.selectKind(kind) }, label = { Text(Kinds.label(kind)) }, colors = colors)
                }
            }
        }
        // The rows below the type start at their first chip for each new type and catalog: a
        // row keeps its scroll position by its place on screen, and the place stays the same
        // while its chips change.
        val catalogs = state.catalogsOfKind
        if (catalogs.size > 1) key("catalogs:${state.kind}") {
            val labels = remember(catalogs) { chipLabels(catalogs) }
            SideRow(contentPadding = rowPadding, spacing = 8.dp) {
                items(catalogs, key = { it.key() }) { catalog ->
                    FilterChip(
                        selected = catalog.key() == state.catalog?.key(),
                        onClick = { vm.selectCatalog(catalog) },
                        label = { Text(labels[catalog.key()] ?: catalog.name) },
                        colors = colors,
                    )
                }
            }
        }
        val genres = state.catalog?.genres.orEmpty().distinct()
        if (genres.isNotEmpty()) key("genres:${state.catalog?.key()}") {
            SideRow(contentPadding = rowPadding, spacing = 8.dp) {
                items(genres, key = { it }) { genre ->
                    FilterChip(selected = genre == state.genre, onClick = { vm.selectGenre(genre) }, label = { Text(genre) }, colors = colors)
                }
            }
        }
    }
}
