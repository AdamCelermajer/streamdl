package dev.streamdl.app.ui.home

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import dev.streamdl.app.ui.account.BarText
import dev.streamdl.app.ui.account.AppPicture
import dev.streamdl.app.ui.account.AccountButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.retryOnReconnect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.streamdl.app.ui.common.windowDp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.PullableMessage
import dev.streamdl.app.ui.common.PosterCard
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class HomeState(
    /** Nothing to show yet: a spinner in place of the rows. */
    val loading: Boolean = true,
    /** The catalogs are being asked (rows may be on screen already). */
    val updating: Boolean = true,
    /** The first rows are arriving one by one and more are to come. */
    val filling: Boolean = false,
    val rows: List<CatalogRow> = emptyList(),
    val featured: MetaPreview? = null,
    val error: String? = null,
    val continueWatching: List<LibraryItem> = emptyList(),
    /** A pull-to-refresh is running (account sync, then the catalogs). */
    val refreshing: Boolean = false,
)

class HomeViewModel : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state
    private var loadJob: Job? = null
    private var reloadJob: Job? = null

    /** Touched on the main thread only, by [loadJob]. */
    private val board = HomeBoard()

    /** Counts the changes of the account and the addons, and how many the rows on the board know of. */
    private var addonsVersion = 0
    private var boardVersion = 0

    /**
     * A login or logout sends several account and addon events in a row: wait until they have
     * all arrived, then load once.
     */
    private fun reloadSoon() {
        addonsVersion++
        // A refresh loads the rows itself when its sync is over.
        if (_state.value.refreshing) return
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            delay(400)
            load()
        }
    }

    init {
        load()
        viewModelScope.launch { HomeNetwork.granted.drop(1).collect { reloadSoon() } }
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            core.events.collect { event ->
                when (event) {
                    is CoreEvent.AddonsChanged, is CoreEvent.AccountChanged -> reloadSoon()
                    is CoreEvent.LibraryChanged -> loadContinueWatching()
                    else -> Unit
                }
            }
        }
    }

    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { loadRows() }
    }

    /**
     * Pull-to-refresh: pulls the account (addons, library and progress from other devices) when
     * signed in and [online], then loads the catalogs again. [onError] gets the reason when
     * either fails.
     */
    fun refresh(online: Boolean, onError: (String) -> Unit) {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        reloadJob?.cancel()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                var said = false
                if (online) {
                    try {
                        CoreProvider.await().sync()
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        said = true
                        onError(t.userMessage())
                    }
                }
                loadRows()
                val state = _state.value
                // The rows of before stay on screen: without a word nothing would seem to have happened.
                if (!said && state.error != null && state.rows.isNotEmpty()) onError(state.error)
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    /**
     * Asks the addons for their catalogs. Each row is shown as soon as it is there; until then
     * the rows of the last load stay (at the start of the app: those that were saved on the
     * device). Returns when every addon has answered or timed out.
     */
    private suspend fun loadRows() {
        _state.update { it.copy(loading = it.rows.isEmpty() && !it.refreshing, updating = true, error = null) }
        loadContinueWatching()
        try {
            val core = CoreProvider.await()
            var filling = board.isEmpty
            // Other addons than at the last load: its rows' places say nothing any more.
            val version = addonsVersion
            val samePlaces = version == boardVersion
            board.begin(samePlaces)
            // The addons are asked at the same time. Offline the screen says so and leads to the
            // downloads: nothing else works there.
            val saved = if (board.isEmpty && Platform.current.isOnline()) {
                viewModelScope.launch {
                    val rows = try {
                        withTimeoutOrNull(SAVED_WAIT_MS) { core.savedHome() }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        null
                    }
                    if (rows.isNullOrEmpty()) return@launch
                    board.seed(rows)
                    filling = false
                    showBoard(final = false)
                }
            } else {
                null
            }
            val id = newRequestId()
            val finished = withTimeoutOrNull(LOAD_LIMIT_MS) {
                core.events
                    .onSubscription { withContext(ioDispatcher) { core.requestHome(id) } }
                    .first { event ->
                        if (event is CoreEvent.HomeRowLoaded && event.requestId == id) {
                            board.put(event.index, event.row)
                            showBoard(final = false, filling = filling)
                        }
                        event is CoreEvent.HomeFinished && event.requestId == id
                    }
            } as? CoreEvent.HomeFinished
            saved?.join()
            val error = if (finished == null) "The addons did not answer." else finished.error
            // Nothing could be loaded: the rows of before stay, unless they are another account's.
            if (error == null || !samePlaces) {
                board.finish(finished?.failed.orEmpty())
                boardVersion = version
            }
            showBoard(final = true, error = error)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            showBoard(final = true, error = t.userMessage())
        }
    }

    /** Puts the board's rows on screen. [final]: the load is over. */
    private fun showBoard(final: Boolean, filling: Boolean = false, error: String? = null) {
        val rows = board.rows
        _state.update {
            // While the first rows come in, the picture goes by the first of them; after a pull
            // to refresh it is chosen anew. Otherwise it stays.
            val keep = if (filling || (final && it.refreshing && error == null)) null else it.featured
            it.copy(
                loading = rows.isEmpty() && !final && !it.refreshing, updating = !final, filling = filling && !final,
                rows = rows, featured = featuredOf(rows, keep), error = error,
            )
        }
    }

    private fun loadContinueWatching() {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                val items = withContext(ioDispatcher) { core.continueWatching().distinctBy { it.id } }
                _state.update { it.copy(continueWatching = items) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    private companion object {
        /** The saved rows are a local file: longer than this something is wrong with it. */
        const val SAVED_WAIT_MS = 1_500L

        /** Every addon has its own, shorter limit in the core; this is only for an event that was lost. */
        const val LOAD_LIMIT_MS = 60_000L
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    app: AppViewModel,
    onOpen: (kind: String, id: String) -> Unit,
    onSearch: () -> Unit,
    onSeeAll: (DiscoverQuery) -> Unit,
    onOpenDownloads: () -> Unit,
    onSignIn: () -> Unit,
    vm: HomeViewModel = viewModel { HomeViewModel() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    // A tap on the Home tab while Home is shown: back to the top.
    LaunchedEffect(listState) {
        app.tabReselected.collect { if (it == Routes.HOME) listState.animateScrollToItem(0) }
    }
    // The window got another shape (rotation, resize, also while another screen was shown). The
    // list would keep its place as a number of pixels into the first row in view, which in the
    // new shape can be the middle of a row of posters with its heading above the screen. Each
    // list item starts with its heading: the first one in view is put at the top instead.
    val window = windowDp()
    val windowShape = "${window.width}x${window.height}"
    var shapeLaidOut by rememberSaveable { mutableStateOf(windowShape) }
    LaunchedEffect(windowShape) {
        if (windowShape != shapeLaidOut) {
            shapeLaidOut = windowShape
            if (listState.firstVisibleItemScrollOffset != 0) listState.scrollToItem(listState.firstVisibleItemIndex)
        }
    }

    Column(Modifier.fillMaxSize()) {
        HomeBar(app, onSearch, onSignIn)
        // Offline, or the catalogs failed: when the connection is there they load by themselves
        // (no second error screen that says to check a connection that is back). Also when the
        // rows of the last time are shown meanwhile.
        val reconnecting = retryOnReconnect(
            online = online,
            failed = state.error != null,
            busy = state.updating || state.refreshing,
            retry = vm::load,
        )
        if (state.loading || (reconnecting && state.rows.isEmpty())) {
            LoadingBox()
            return@Column
        }
        // Pulling down syncs the account and loads the catalogs again, also from an empty or failed screen.
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.rows.isEmpty() -> {
                    if (!online) {
                        PullableMessage(
                            Icons.Rounded.CloudOff, "You are offline",
                            actionLabel = "Open downloads", onAction = onOpenDownloads,
                        )
                    } else {
                        PullableMessage(Icons.Rounded.CloudOff, "Could not load the catalog", detail = state.error, actionLabel = "Try again", onAction = vm::load)
                    }
                }
                state.rows.isEmpty() && state.continueWatching.isEmpty() -> PullableMessage(
                    Icons.Rounded.Extension, "Nothing to show yet",
                    actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) },
                )
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                    val featured = state.featured
                    if (featured != null) {
                        item(key = "featured", contentType = "featured") {
                            Featured(featured, onClick = {
                                TitleCache.tapped(featured)
                                onOpen(featured.kind, featured.id)
                            })
                        }
                    }
                    if (state.continueWatching.isNotEmpty()) {
                        item(key = "continue", contentType = "continue") {
                            SectionLabel("Continue watching")
                            ContinueRow(state.continueWatching, onOpen, onRemove = app::dismissContinueWatching)
                        }
                    }
                    items(state.rows, key = { it.id }, contentType = { "row" }) { row ->
                        SectionLabel(row.title) {
                            val query = row.discover
                            if (query != null) TextButton(onClick = { onSeeAll(query) }) { Text("See all") }
                        }
                        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
                                PosterCard(
                                    item,
                                    width = if (item.posterShape == PosterShape.LANDSCAPE) 200.dp else 116.dp,
                                    onClick = {
                                        TitleCache.tapped(item)
                                        onOpen(item.kind, item.id)
                                    },
                                )
                            }
                        }
                    }
                    if (state.filling) {
                        item(key = "filling", contentType = "filling") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The top of the home page: the app's mark, a field that opens the search, and the account. */
@Composable
private fun HomeBar(app: AppViewModel, onSearch: () -> Unit, onSignIn: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppPicture("mark", Modifier.size(40.dp).clip(CircleShape))
        Spacer(Modifier.width(10.dp))
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape).background(Palette.Slate)
                .clickable(role = Role.Button, onClickLabel = "Search", onClick = onSearch).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            BarText { Text("Search", style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.width(6.dp))
        AccountButton(app, onSignIn)
    }
}

@Composable
private fun Featured(item: MetaPreview, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .fillMaxWidth()
            .height(210.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick),
    ) {
        WidePicture(item.kind, item.background, item.poster ?: item.logo, item.name, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6090B10)))))
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
            Text("FEATURED", style = MaterialTheme.typography.labelSmall, color = Palette.Amber)
            Text(item.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val line = listOfNotNull(item.releaseInfo, item.genres.take(2).joinToString(" / ").ifBlank { null }).joinToString("  ·  ")
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ContinueRow(items: List<LibraryItem>, onOpen: (kind: String, id: String) -> Unit, onRemove: ((LibraryItem) -> Unit)? = null) {
    val rowState = rememberLazyListState()
    // Another title is first now (it was just watched, or a sync brought it): the row shows it.
    // A lazy row keeps the poster that was first in view where it is, so the new first one
    // would come in off screen to its left. Not when the row merely comes back as it was (the
    // return from a title's page): its place is kept then.
    val firstId = items.firstOrNull()?.id
    var firstShown by rememberSaveable { mutableStateOf(firstId) }
    LaunchedEffect(firstId) {
        if (firstId != firstShown) {
            firstShown = firstId
            rowState.scrollToItem(0)
        }
    }
    LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(items, key = { it.id }, contentType = { "continue" }) { item ->
            ContinueCard(
                item,
                onOpen = {
                    TitleCache.tapped(item)
                    onOpen(item.kind, item.id)
                },
                onRemove = onRemove?.let { remove -> { remove(item) } },
            )
        }
    }
}

/**
 * A title in progress: the poster with how far it is, the name, and a menu (the dots, or a long
 * press on the poster) to take it out of the row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(item: LibraryItem, onOpen: () -> Unit, onRemove: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    val left = remainingText(item)
    Column(Modifier.width(132.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(MaterialTheme.shapes.small)
                .combinedClickable(
                    onClickLabel = "Play ${item.name}",
                    onLongClickLabel = if (onRemove != null) "More options" else null,
                    onLongClick = if (onRemove != null) ({ menu = true }) else null,
                    onClick = onOpen,
                ),
        ) {
            Artwork(item.poster, item.name, Modifier.fillMaxSize())
            // A play badge: the tap continues the title.
            Box(
                Modifier.align(Alignment.Center).size(40.dp).clip(CircleShape).background(Color(0x99090B10)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(24.dp))
            }
            ThinProgress(item.progress, Modifier.align(Alignment.BottomCenter), height = 4.dp)
            NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                Text(item.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Here for its new episodes only: the one it stopped at was watched.
                val line = if (item.newEpisodes > 0 && item.positionMs <= 0) "" else listOfNotNull(episodeCode(item.season, item.episode), left).joinToString(" · ")
                if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onRemove != null) {
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More options for ${item.name}", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Palette.SlateHigh) {
                        DropdownMenuItem(
                            text = { Text("Remove from Continue watching") },
                            leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null) },
                            onClick = {
                                menu = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** "49 min left" for a title in progress whose length is known. */
private fun remainingText(item: LibraryItem): String? {
    if (item.durationMs <= 0 || item.positionMs <= 0) return null
    val secs = ((item.durationMs - item.positionMs) / 1000).coerceAtLeast(0)
    return if (secs < 60) null else formatEta(secs)
}
