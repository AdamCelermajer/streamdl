package dev.streamdl.app.ui.home

import dev.streamdl.app.ui.common.expectPictures
import dev.streamdl.app.ui.common.picturesAhead
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.posterWidth
import dev.streamdl.app.ui.desk.rowWidth
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.atMouse
import dev.streamdl.app.ui.desk.handOverLink
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.account.AccountButton
import dev.streamdl.app.ui.account.AppPicture
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.BlankPosterRow
import dev.streamdl.app.ui.common.DropdownMenuItem
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.PageTop
import dev.streamdl.app.ui.common.PosterCard
import dev.streamdl.app.ui.common.PullableMessage
import dev.streamdl.app.ui.common.RemotePlace
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.SidePicture
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.TextScale
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.Titled
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.posterClick
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remoteFrame
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.tv.MessagePage
import dev.streamdl.app.ui.tv.Plan
import dev.streamdl.app.ui.tv.PosterWidth
import dev.streamdl.app.ui.tv.Show
import dev.streamdl.app.ui.tv.TvBlankHome
import dev.streamdl.app.ui.tv.TvHome
import dev.streamdl.app.ui.tv.TvTile
import dev.streamdl.app.ui.tv.front
import dev.streamdl.app.ui.tv.stillOf
import dev.streamdl.app.ui.tv.rememberGoingOn
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class HomeState(
    /** Nothing to show yet: blank shapes in place of the rows. */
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

/** The rows Home had the last time. The app's first pictures are made of them before there is a Home: they are read once, for both. */
object SavedRows {
    private class Read(val user: String?, val at: Long, val rows: List<HomeRow>)

    /** Home comes a second or two after the pictures, or much later. Then they are read anew: the addons can be others. */
    private const val FRESH_MS = 20_000L

    private val ahead = atomic<Deferred<Read>?>(null)

    /** For the pictures. Read in [scope], not in that of the pictures: Home waits for the same ones. */
    suspend fun readAhead(scope: CoroutineScope, core: StreamCore): List<HomeRow> {
        val read = scope.async(ioDispatcher) {
            val user = core.user()?.id
            Read(user, monotonicMillis(), core.savedHome())
        }
        ahead.value = read
        return read.await().rows
    }

    /** They are given away once, and only to the one they were read for. */
    suspend fun forHome(core: StreamCore, now: Long = monotonicMillis()): List<HomeRow> {
        val read = ahead.getAndSet(null)
        val known = try {
            read?.await()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        }
        if (known != null && now - known.at < FRESH_MS && known.user == withContext(ioDispatcher) { core.user()?.id }) return known.rows
        return core.savedHome()
    }
}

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
                        val core = CoreProvider.await()
                        core.forgetAnswers()
                        core.sync()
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
                        withTimeoutOrNull(SAVED_WAIT_MS) { SavedRows.forHome(core) }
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
            // The picture stays, also while the first rows come in (it would change under the finger);
            // after a pull to refresh it is chosen anew.
            val keep = if (final && it.refreshing && error == null) null else it.featured
            it.copy(
                loading = rows.isEmpty() && !final && !it.refreshing, updating = !final, filling = filling && !final,
                rows = rows, featured = featuredOf(rows, keep, pictured = onTv), error = error,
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
    if (LocalDesk.current != null) {
        DeskHome(app, vm, state, online, onOpen, onSeeAll, onOpenDownloads)
        return
    }

    val listState = rememberLazyListState()
    // A tap on the Home tab while Home is shown: back to the top.
    LaunchedEffect(listState) {
        app.tabReselected.collect { if (it == Routes.HOME) listState.animateScrollToItem(0) }
    }
    // The window got another shape (rotation, resize, also while another screen was shown). The
    // list would keep its place as a number of pixels into the first row in view, which in the
    // new shape can be the middle of a row of posters with its heading above the screen. Each
    // list item starts with its heading: the first one in view is put at the top instead.
    val posters = posterWidth()
    val wides = rowWidth(200.dp)
    val window = windowDp()
    val windowShape = "${window.width}x${window.height}"
    var shapeLaidOut by rememberSaveable { mutableStateOf(windowShape) }
    LaunchedEffect(windowShape) {
        if (windowShape != shapeLaidOut) {
            shapeLaidOut = windowShape
            if (listState.firstVisibleItemScrollOffset != 0) listState.scrollToItem(listState.firstVisibleItemIndex)
        }
    }

    val remote = rememberRemotePlace()
    Column(Modifier.fillMaxSize()) {
        if (!onTv) HomeBar(app, onSearch, onSignIn)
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
            if (onTv) TvBlankHome() else BlankHome()
            return@Column
        }
        if (onTv && state.rows.isEmpty() && state.continueWatching.isEmpty()) {
            Show(null, Plan.Dark)
        }
        // Pulling down syncs the account and loads the catalogs again, also from an empty or failed screen.
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.rows.isEmpty() -> {
                    if (!online && onTv) {
                        MessagePage("No connection", "Your downloads still play.", "Try again", vm::load, lit = false, more = listOf("Downloads" to onOpenDownloads))
                    } else if (!online) {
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
                onTv -> TvHome(state, listState, remote, rememberGoingOn(app, onOpen), onOpen, onSeeAll, onRemove = app::dismissContinueWatching)
                else -> LazyColumn(Modifier.fillMaxSize().scrolls(listState), state = listState, contentPadding = PaddingValues(bottom = 24.dp), cacheWindow = picturesAhead(listState)) {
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
                        SideRow(pictures = if (row.items.firstOrNull()?.posterShape == PosterShape.LANDSCAPE) wides * 9 / 16 else posters * 1.5f) {
                            items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
                                PosterCard(
                                    item,
                                    width = if (item.posterShape == PosterShape.LANDSCAPE) wides else posters,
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
                            Box(Modifier.pulse(rememberPulse()).loading()) { BlankPosterRow() }
                        }
                    }
                }
            }
        }
    }
}

/** The page before anything is known: its picture and its rows as shapes. */
@Composable
private fun BlankHome() {
    Column(Modifier.fillMaxSize().clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true).pulse(rememberPulse()).loading()) {
        Box(Modifier.padding(horizontal = PageSide, vertical = 6.dp).fillMaxWidth().height(featuredHeight()).background(Palette.Slate, MaterialTheme.shapes.large))
        repeat(3) { BlankPosterRow() }
    }
}

/** Less in a low window (a phone on its side), where the rows would be off the screen; more on a tablet. */
@Composable
private fun featuredHeight(): Dp {
    val window = windowDp()
    return when {
        // With a whole row below it.
        onTv -> 156.dp
        window.height < 480 -> 168.dp
        window.width >= 600 -> 260.dp
        else -> 210.dp
    }
}

/** The top of the home page: the app's mark, a field that opens the search, and the account. */
@Composable
private fun HomeBar(app: AppViewModel, onSearch: () -> Unit, onSignIn: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = PageSide, end = PageSide - 8.dp, top = PageTop, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppPicture("mark", Modifier.size(40.dp).clip(CircleShape))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).background(Palette.Slate)
                    .clickable(interactionSource = null, indication = markIn(CircleShape), role = Role.Button, onClickLabel = "Search", onClick = onSearch).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                TextScale { Text("Search", style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Spacer(Modifier.width(6.dp))
        AccountButton(app, onSignIn)
    }
}

@Composable
private fun Featured(item: MetaPreview, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = PageSide, vertical = 6.dp)
            .fillMaxWidth()
            .heightIn(min = featuredHeight())
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick).handOverLink(),
    ) {
        WidePicture(item.kind, item.background, item.poster ?: item.logo, item.name, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Palette.Ink.copy(alpha = 0.9f)))))
        // (The largest text sizes make the picture higher, not the title shorter.)
        Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, top = 48.dp, bottom = 16.dp)) {
            Text("FEATURED", style = Overline, color = Palette.Amber)
            Text(item.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val line = listOfNotNull(item.releaseInfo, item.genres.take(2).joinToString(" / ").ifBlank { null }).joinToString("  ·  ")
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The place of a row whose first title, [firstId], is the one watched last. */
@Composable
internal fun rememberNewestFirst(firstId: String?): LazyListState {
    val rowState = rememberLazyListState()
    // Another title is first now (it was just watched, or a sync brought it): the row shows it.
    // A lazy row keeps the poster that was first in view where it is, so the new first one
    // would come in off screen to its left. Not when the row merely comes back as it was (the
    // return from a title's page): its place is kept then.
    var firstShown by rememberSaveable { mutableStateOf(firstId) }
    LaunchedEffect(firstId) {
        if (firstId != firstShown) {
            firstShown = firstId
            rowState.scrollToItem(0)
        }
    }
    return rowState
}

@Composable
fun ContinueRow(items: List<LibraryItem>, onOpen: (kind: String, id: String) -> Unit, onRemove: ((LibraryItem) -> Unit)? = null) {
    val rowState = rememberNewestFirst(items.firstOrNull()?.id)
    val width = rowWidth(132.dp)
    SideRow(state = rowState, pictures = width * 1.5f) {
        items(items, key = { it.id }, contentType = { "continue" }) { item ->
            ContinueCard(
                item, width,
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
private fun ContinueCard(item: LibraryItem, width: Dp, onOpen: () -> Unit, onRemove: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    var mouse by remember { mutableStateOf<Offset?>(null) }
    val open = { at: Offset? ->
        mouse = at
        menu = true
    }
    val left = remainingText(item)
    Column(Modifier.width(width)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(MaterialTheme.shapes.small).expectPictures(item.poster, stillOf(item.id, item.kind))
                .combinedClickable(
                    onClickLabel = "Play ${item.name}",
                    onLongClickLabel = if (onRemove != null) "More options" else null,
                    onLongClick = if (onRemove != null) ({ open(null) }) else null,
                    onClick = onOpen,
                ).then(if (onRemove != null) Modifier.rightClick(open) else Modifier).handOverLink(),
        ) {
            Artwork(item.poster, item.name, Modifier.fillMaxSize(), showTitle = false)
            // A play badge: the tap continues the title.
            Box(
                Modifier.align(Alignment.Center).size(40.dp).clip(CircleShape).background(Palette.Ink.copy(alpha = 0.6f)),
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
                // As large as a finger needs: it reaches into the gap to the next one.
                Box(Modifier.layout { measurable, constraints ->
                    val button = measurable.measure(Constraints())
                    val over = 8.dp.roundToPx()
                    layout(button.width - 2 * over, button.height - over) { button.place(-over, -over) }
                }) {
                    IconButton(onClick = { open(null) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More options for ${item.name}", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.atMouse(mouse)) {
                        Menu(expanded = menu, onDismiss = { menu = false }) {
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
}

/** "49 min left" for a title in progress whose length is known. */
internal fun remainingText(item: LibraryItem): String? {
    if (item.durationMs <= 0 || item.positionMs <= 0) return null
    val secs = ((item.durationMs - item.positionMs) / 1000).coerceAtLeast(0)
    return if (secs < 60) null else formatEta(secs)
}
