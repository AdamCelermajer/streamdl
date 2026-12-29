package dev.streamdl.app.ui.discover

import androidx.compose.foundation.lazy.grid.GridCells
import dev.streamdl.app.ui.common.expectPictures
import dev.streamdl.app.ui.common.picturesAhead
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.posterCells
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverCatalog
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.BlankPoster
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.PosterTile
import dev.streamdl.app.ui.common.RemotePlace
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.asksAhead
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.tv.BlankGrid
import dev.streamdl.app.ui.tv.GridFrom
import dev.streamdl.app.ui.tv.GridRoom
import dev.streamdl.app.ui.tv.POSTERS_ACROSS
import dev.streamdl.app.ui.tv.Plan
import dev.streamdl.app.ui.tv.PosterGap
import dev.streamdl.app.ui.tv.TvGridPage
import dev.streamdl.app.ui.tv.TvPick
import dev.streamdl.app.ui.tv.TvStrip
import dev.streamdl.app.ui.tv.TvTile
import dev.streamdl.app.ui.tv.front
import dev.streamdl.app.ui.tv.isTelevision
import dev.streamdl.app.ui.tv.rememberSpotlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
    /** Counts the lists that took the place of another: each is seen from its top. */
    val lists: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val nextSkip: Int = 0,
    val error: String? = null,
) {
    val catalogsOfKind: List<DiscoverCatalog> get() = catalogs.filter { it.kind == kind }
}

/** So long the titles of before stay while others are asked for: most lists are there by then. */
private const val OLD_MS = 150L

/** The list that was chosen last, remembered on the device. */
class ChosenList(private val store: KeyValueStore) {
    init {
        // (Up to 0.8.0 the addon's address was in it, which can have a password.)
        if (store.getString("list") != null) store.putString("list", null)
    }

    /** No address, as nothing secret belongs into the settings: of it only enough to tell two addons of one name apart. */
    private fun DiscoverCatalog.mark() = "$addonName|${addonUrl.hashCode() and 0xffff}|$catalogId|$kind"

    fun save(catalog: DiscoverCatalog, genre: String?) {
        store.putString("chosen", catalog.mark())
        store.putString("group", genre)
    }

    /** The list and the group in it, where they are still there. */
    fun of(catalogs: List<DiscoverCatalog>): Pair<DiscoverCatalog, String?>? {
        val mark = store.getString("chosen") ?: return null
        val catalog = catalogs.firstOrNull { it.mark() == mark } ?: return null
        return catalog to store.getString("group")?.takeIf { it in catalog.genres }
    }
}

/** [takes]: the kinds it is about. [waits]: it asks for no titles until it is [open]ed. [chosen]: it starts with the list of last time. */
class DiscoverViewModel(private val takes: (kind: String) -> Boolean = { true }, private var waits: Boolean = false, private val chosen: ChosenList? = null) : ViewModel() {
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

    fun open() {
        if (!waits) return
        waits = false
        if (_state.value.catalog != null) loadPage(reset = true)
    }

    fun loadCatalogs() {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                val catalogs = withContext(ioDispatcher) { core.discoverCatalogs().filter { takes(it.kind) }.distinctBy { it.key() } }
                val kinds = catalogs.map { it.kind }.distinct()
                val old = _state.value
                _state.update { it.copy(ready = true, catalogs = catalogs, kinds = kinds, error = null) }
                val wanted = pending
                pending = null
                val same = old.catalog?.let { o -> catalogs.firstOrNull { it.key() == o.key() } }
                when {
                    wanted != null -> apply(wanted)
                    same != null -> {
                        // (Its addon can have other groups by now.)
                        val genre = same.groupFor(old.genre)
                        _state.update { it.copy(catalog = same, genre = genre) }
                        if (old.items.isEmpty() || genre != old.genre) loadPage(reset = true)
                    }
                    catalogs.isNotEmpty() -> chosen?.of(catalogs).let { last -> show(last?.first ?: catalogs.first(), last?.second) }
                    else -> {
                        // (Also what is on its way from one that is gone.)
                        pageJob?.cancel()
                        _state.update { it.copy(kind = null, catalog = null, genre = null, items = emptyList(), hasMore = false, loading = false, loadingMore = false, error = null) }
                    }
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

    private fun DiscoverCatalog.groupFor(genre: String?): String? = genre?.takeIf { it in genres } ?: if (genreRequired) genres.firstOrNull() else null

    private fun selectCatalog(catalog: DiscoverCatalog, genre: String?) {
        show(catalog, genre)
        chosen?.save(catalog, _state.value.genre)
    }

    private fun show(catalog: DiscoverCatalog, genre: String?) {
        _state.update { it.copy(kind = catalog.kind, catalog = catalog, genre = catalog.groupFor(genre)) }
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
        chosen?.save(s.catalog, genre)
        loadPage(reset = true)
    }

    /** Asks for all of it again. */
    fun reload() {
        if (_state.value.catalog == null) loadCatalogs() else loadPage(reset = true, fresh = true)
    }

    fun retry() {
        if (_state.value.catalog == null) loadCatalogs() else loadPage(reset = _state.value.items.isEmpty())
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.loadingMore || !s.hasMore) return
        loadPage(reset = false)
    }

    /** [fresh]: not what the addon answered a while ago. */
    private fun loadPage(reset: Boolean, fresh: Boolean = false) {
        val s = _state.value
        val catalog = s.catalog ?: return
        if (waits) return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _state.update {
                if (reset) it.copy(loading = true, loadingMore = false, hasMore = false, nextSkip = 0, error = null)
                else it.copy(loadingMore = true, error = null)
            }
            val old = if (!reset) null else launch {
                delay(OLD_MS)
                _state.update { it.copy(items = emptyList(), lists = it.lists + 1) }
            }
            try {
                val core = CoreProvider.await()
                if (fresh) core.forgetAnswers()
                val skip = if (reset) 0 else s.nextSkip
                val page = core.discover(DiscoverQuery(catalog.addonUrl, catalog.catalogId, catalog.kind, s.genre, skip))
                old?.cancel()
                _state.update {
                    val merged = withIds(if (reset) emptyList() else it.items, page.items)
                    // A page that adds nothing new would make the grid ask for it forever.
                    val grew = merged.size > (if (reset) 0 else it.items.size)
                    it.copy(loading = false, loadingMore = false, items = merged, lists = if (reset) it.lists + 1 else it.lists, hasMore = page.hasMore && grew, nextSkip = page.nextSkip)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                old?.cancel()
                _state.update { it.copy(loading = false, loadingMore = false, items = if (reset) emptyList() else it.items, hasMore = false, error = t.userMessage()) }
            }
        }
    }

    private fun withIds(old: List<MetaPreview>, new: List<MetaPreview>): List<MetaPreview> = (old + new).distinctBy { it.id }
}

/** [then] comes when another list took the place of the last one, before it is drawn; not on the way back to the page. */
@Composable
internal fun OnNewList(lists: Int, then: () -> Unit) {
    var seen by rememberSaveable { mutableIntStateOf(lists) }
    if (seen != lists) SideEffect {
        seen = lists
        then()
    }
}

@Composable
fun DiscoverScreen(
    app: AppViewModel,
    onOpen: (kind: String, id: String) -> Unit,
    onSearch: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    vm: DiscoverViewModel = viewModel { DiscoverViewModel(takes = { !onTv || !isTelevision(it) }) },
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
    val remote = rememberRemotePlace()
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
    val asking = state.items.isEmpty() && (state.loading || (state.error != null && reconnecting))
    val light = rememberPulse(moving = asking || !state.ready)
    // Another catalog: from its top, also when the last one was scrolled far down.
    OnNewList(state.lists) { gridState.requestScrollToItem(0) }
    // The next page is asked for two rows before the end of what is here.
    LaunchedEffect(state.nextSkip, state.items.size, state.hasMore, state.lists) {
        if (!state.hasMore) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) + 2 * it.maxSpan >= state.items.size } }.first { it }
        vm.loadMore()
    }
    if (LocalDesk.current != null) return DeskDiscover(app, state, vm, gridState, asking, reconnecting, light, onOpen, onOpenDownloads)

    if (onTv) return TvDiscover(state, vm, gridState, remote, asking, reconnecting, onOpen)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Discover") {
            IconButton(onClick = onSearch) { Icon(Icons.Rounded.Search, contentDescription = "Search") }
        }
        if (pinned && state.ready && state.catalog != null) {
            Filters(state, vm, PaddingValues(horizontal = PageSide), Modifier.padding(bottom = 8.dp))
        }
        when {
            !state.ready || (state.catalog == null && state.error != null && reconnecting) -> BlankCatalog(light)
            state.catalog == null && state.error != null -> MessageBox(Icons.Rounded.CloudOff, "Could not load the catalogs", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
            state.catalog == null -> MessageBox(Icons.Rounded.Extension, "No catalogs", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
            else -> LazyVerticalGrid(
                columns = posterCells(),
                modifier = Modifier.fillMaxSize().scrolls(gridState),
                state = gridState,
                contentPadding = PaddingValues(start = PageSide, end = PageSide, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                cacheWindow = picturesAhead(gridState),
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
                            }, modifier = Modifier.asksAhead(item.kind, item.id).expectPictures(item.poster, item.background), year = item.year, asFile = asFile, kind = item.kind)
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

/** On a television: the kinds as words, what else can be chosen behind one key each, and seven posters across. */
@Composable
private fun TvDiscover(state: DiscoverState, vm: DiscoverViewModel, grid: LazyGridState, remote: RemotePlace, asking: Boolean, reconnecting: Boolean, onOpen: (kind: String, id: String) -> Unit) {
    val spotlight = rememberSpotlight(state.items.firstOrNull()?.front(), Plan.Dark)
    if (state.ready && state.catalog == null && !(state.error != null && reconnecting)) {
        if (state.error != null) MessageBox(House.offline, "Could not load the catalogs", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
        else MessageBox(House.addon, "No catalogs", detail = "Addons bring the lists of films and series.", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
        return
    }
    TvGridPage(
        spotlight,
        strip = { TvStrip(state.kinds, { Kinds.label(it) }, { it == state.kind }, vm::selectKind) },
        choices = {
            val catalogs = state.catalogsOfKind
            val labels = remember(catalogs) { chipLabels(catalogs) }
            if (catalogs.size > 1) TvPick("List", state.catalog?.let { labels[it.key()] ?: it.name }.orEmpty(), catalogs, { labels[it.key()] ?: it.name }, { it.key() == state.catalog?.key() }, vm::selectCatalog)
            val genres = state.catalog?.genres.orEmpty().distinct()
            if (genres.isNotEmpty()) {
                val all = if (state.catalog?.genreRequired == true) genres else listOf<String?>(null) + genres
                TvPick("Genre", state.genre ?: "All genres", all, { it ?: "All genres" }, { it == state.genre }, { genre -> if (genre != state.genre) vm.selectGenre(genre ?: state.genre.orEmpty()) })
            }
        },
    ) {
        when {
            asking || !state.ready || state.catalog == null -> BlankGrid()
            state.items.isEmpty() -> Column(Modifier.padding(start = PageSide, top = 12.dp)) {
                Text(if (state.error != null) "Could not load this list" else "Nothing in this list", style = MaterialTheme.typography.headlineMedium)
                Text(if (state.error != null) asSentence(state.error) else "Another genre or list may have more.", Modifier.padding(top = 6.dp).widthIn(max = 480.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Read)
                if (state.error != null) Button(vm::retry, Modifier.padding(top = 20.dp).remotePlace(remote, "retry", first = true)) { Text("Try again") }
            }
            else -> GridFrom {
                LazyVerticalGrid(GridCells.Fixed(POSTERS_ACROSS), Modifier.fillMaxSize(), grid, contentPadding = GridRoom, horizontalArrangement = Arrangement.spacedBy(PosterGap), verticalArrangement = Arrangement.spacedBy(PosterGap)) {
                    items(state.items, key = { it.id }, contentType = { "poster" }) { item ->
                        TvTile(
                            remember(item) { item.front() }, item.posterShape,
                            onClick = {
                                TitleCache.tapped(item)
                                onOpen(item.kind, item.id)
                            },
                            modifier = Modifier.remotePlace(remote, item.id, first = item === state.items.first()), asText = remember(item) { item.showsAsText() },
                        )
                    }
                    if (state.hasMore || state.loadingMore) item(key = "more", span = { GridItemSpan(maxLineSpan) }, contentType = "more") {
                        LaunchedEffect(state.nextSkip, state.items.size, state.lists) { vm.loadMore() }
                        Spacer(Modifier.height(60.dp))
                    } else if (state.error != null) item(key = "moreError", span = { GridItemSpan(maxLineSpan) }, contentType = "moreError") {
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(vm::retry) { Text("Load more") }
                            Text(state.error, style = MaterialTheme.typography.bodyMedium, color = Stage.Mid, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
            Row(Modifier.fillMaxWidth().padding(start = PageSide).height(50.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                (if (row == 0) listOf(72, 72) else listOf(92, 76, 104)).forEach { Blank(Modifier.size(it.dp, 32.dp)) }
            }
        }
        LazyVerticalGrid(
            columns = posterCells(), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = PageSide, end = PageSide, top = 8.dp),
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
