package dev.streamdl.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.WindowDp
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Fade
import dev.streamdl.app.ui.desk.KeptFocus
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.LocalPageMenu
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.PostersAhead
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.TopHeight
import dev.streamdl.app.ui.desk.forgetsFocus
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.keepsFocus
import dev.streamdl.app.ui.desk.menuKey
import dev.streamdl.app.ui.desk.rememberKeptFocus
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.discover.BlankPictureLine
import dev.streamdl.app.ui.discover.FactsLine
import dev.streamdl.app.ui.discover.LinesGap
import dev.streamdl.app.ui.discover.LogoPicture
import dev.streamdl.app.ui.discover.PictureLine
import dev.streamdl.app.ui.discover.PictureShape
import dev.streamdl.app.ui.discover.PosterLine
import dev.streamdl.app.ui.discover.TitleArt
import dev.streamdl.app.ui.discover.TitleName
import dev.streamdl.app.ui.discover.WatchAndLibrary
import dev.streamdl.app.ui.discover.WatchedLine
import dev.streamdl.app.ui.discover.fadesAtTop
import dev.streamdl.app.ui.discover.kindIcon
import dev.streamdl.app.ui.discover.outlined
import dev.streamdl.app.ui.discover.stillWidth
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Home on a computer: a large picture up to the window's edge, what goes on from where it stopped with one
// click, and the rows of the addons, each on one line. (By touch: HomeScreen.kt.)

/** The sizes of what is at the top, by the window's. */
private class TopSizes(val high: Dp, val art: Dp, val text: Dp, val logo: Dp, val name: Int)

private val Large = TopSizes(high = 522.dp, art = 760.dp, text = 640.dp, logo = 560.dp, name = 104)
private val Small = TopSizes(high = 402.dp, art = 640.dp, text = 560.dp, logo = 460.dp, name = 88)

/** Small on a laptop, where the rows are to be seen too. */
private val WindowDp.top: TopSizes get() = if (width < 1628 || height < 960) Small else Large

@Composable
internal fun DeskHome(
    app: AppViewModel, home: HomeViewModel, state: HomeState, online: Boolean,
    onOpen: (kind: String, id: String) -> Unit, onSeeAll: (DiscoverQuery) -> Unit, onOpenDownloads: () -> Unit,
    vm: DeskHomeViewModel = viewModel { DeskHomeViewModel() },
    streams: StreamsViewModel = viewModel { StreamsViewModel() },
) {
    val list = rememberLazyListState()
    LaunchedEffect(list) {
        app.tabReselected.collect { if (it == Routes.HOME) list.animateScrollToItem(0) }
    }
    val reconnecting = retryOnReconnect(online = online, failed = state.error != null, busy = state.updating || state.refreshing, retry = home::load)
    PlaysWhileInFront(streams)
    val kept = rememberKeptFocus()

    val window = windowDp()
    // Its tone comes with the picture; it is known already when one comes back to the page.
    val ground = LocalGround.current
    val art = state.featured?.background?.ifBlank { null }
    LaunchedEffect(ground, art) { if (art == null) ground.plain() else ground.of(art) }
    KeepsItsRow(list, "${window.width}x${window.height}")
    if (state.loading || (reconnecting && state.rows.isEmpty())) return BlankDeskHome(window.top)
    RefreshBox(isRefreshing = state.refreshing, onRefresh = { home.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
        when {
            state.error != null && state.rows.isEmpty() && state.continueWatching.isEmpty() -> Message {
                if (!online) MessageBox(Ph.Offline, "You are offline", actionLabel = "Open downloads", onAction = onOpenDownloads)
                else MessageBox(Ph.Offline, "Could not load the catalog", detail = state.error, actionLabel = "Try again", onAction = home::load)
            }
            state.rows.isEmpty() && state.continueWatching.isEmpty() -> Message {
                MessageBox(Ph.Addons, "Nothing to show yet", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
            }
            else -> Rows(app, vm, streams, state, online, list, kept, onOpen, onSeeAll, home::load)
        }
    }
}

/** What is started here goes to the player only while this page is in front, as on a title's page. */
@Composable
internal fun PlaysWhileInFront(streams: StreamsViewModel) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(streams, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            streams.playRequests.collect { PlayerLauncher.play(it) }
        }
    }
    LifecycleResumeEffect(streams) {
        onPauseOrDispose { streams.cancelPlay() }
    }
}

/** The [window] got another shape: the row that was at the top is there again, with its heading. */
@Composable
private fun KeepsItsRow(list: LazyListState, window: String) {
    var laidOut by rememberSaveable { mutableStateOf(window) }
    val top = with(LocalDensity.current) { TopHeight.roundToPx() }
    LaunchedEffect(window) {
        if (window == laidOut) return@LaunchedEffect
        laidOut = window
        if (list.firstVisibleItemIndex > 0) list.scrollToItem(list.firstVisibleItemIndex, -top)
    }
}

@Composable
private fun Message(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(top = TopHeight)) { content() }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Rows(
    app: AppViewModel, vm: DeskHomeViewModel, streams: StreamsViewModel, state: HomeState, online: Boolean, list: LazyListState, kept: KeptFocus,
    onOpen: (kind: String, id: String) -> Unit, onSeeAll: (DiscoverQuery) -> Unit, onRetry: () -> Unit,
) {
    val open = { item: MetaPreview ->
        TitleCache.tapped(item)
        onOpen(item.kind, item.id)
    }
    val details = { item: LibraryItem ->
        TitleCache.tapped(item)
        onOpen(item.kind, item.id)
    }
    val play = { item: LibraryItem ->
        when (val now = goOn(item, item.stoppedIn?.let { app.offlineFiles.value[offlineKey(item.id, it)] }, online, vm.look(item)?.episode)) {
            is GoOn.File -> PlayerLauncher.play(now.request)
            is GoOn.Stream -> {
                // (For the page that opens when it does not start.)
                TitleCache.tapped(item)
                streams.resume(now.target, orPage = true)
            }
            GoOn.Page -> details(item)
            GoOn.Offline -> app.say("You are offline")
        }
    }
    val starting = remember(streams) { streams.state.map { it.directVideoId }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    val sideways = LocalBringIntoViewSpec.current
    PostersAhead(state.rows)
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberBelowTheBar()) {
        LazyColumn(
            Modifier.fillMaxSize().forgetsFocus(kept).scrolls(list).fadesAtTop(TopHeight) { list.under(96.dp.toPx()) }.keepsTheBarFree(list), state = list,
            contentPadding = PaddingValues(top = if (state.featured == null) TopHeight + 18.dp else 0.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(LinesGap),
        ) {
            state.featured?.let { featured ->
                item(key = "featured", contentType = "featured") {
                    LaunchedEffect(featured.kind, featured.id, online) { vm.show(featured) }
                    BigPicture(featured, vm, kept, onOpen = { open(featured) }, onLibrary = { vm.toggleLibrary(app::say) }, onKeys = { scope.launch { list.animateScrollToItem(0) } })
                }
            }
            if (state.continueWatching.isNotEmpty()) item(key = "continue", contentType = "continue") {
                val width = stillWidth()
                PictureLine("Continue watching", width * 9 / 16, kept, state = rememberNewestFirst(state.continueWatching.first().id), sideways = sideways) {
                    items(state.continueWatching, key = { it.id }, contentType = { "still" }) { item ->
                        LaunchedEffect(item.id, item.stoppedIn, online) { vm.find(item) }
                        InProgress(item, vm.look(item), starting, { play(item) }, { details(item) }, { app.dismissContinueWatching(item) }, Modifier.keepsFocus(kept, "continue ${item.id}").width(width))
                    }
                }
            }
            items(state.rows, key = { it.id }, contentType = { "row" }) { row -> PosterLine(row, kept, open, onAll = row.discover?.let { query -> { onSeeAll(query) } }, sideways) }
            if (state.error != null && state.rows.isEmpty()) item(key = "error", contentType = "error") {
                Box(Modifier.fillMaxWidth().height(240.dp)) {
                    if (!online) MessageBox(Ph.Offline, "You are offline")
                    else MessageBox(Ph.Offline, "Could not load the catalog", detail = state.error, actionLabel = "Try again", onAction = onRetry)
                }
            }
            if (state.filling) item(key = "filling", contentType = "filling") { Box(Modifier.pulse(rememberPulse()).loading()) { BlankPictureLine() } }
        }
    }
}

/** What the keys go to is shown below the bar at the top, with the heading of its row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberBelowTheBar(): BringIntoViewSpec {
    val density = LocalDensity.current
    return remember(density) {
        val top = with(density) { (TopHeight + 48.dp).toPx() }
        val below = with(density) { 16.dp.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = scrollInto(offset, size, top, containerSize - below)
        }
    }
}

/** How far to scroll for something at [offset], [size] high, to be between [top] and [bottom]; its upper end first. */
internal fun scrollInto(offset: Float, size: Float, top: Float, bottom: Float): Float = when {
    offset < top -> offset - top
    offset + size > bottom -> minOf(offset + size - bottom, offset - top)
    else -> 0f
}

/** 0: the page is at its top, and the bar over it is clear; 1: rows pass under it. */
private fun LazyListState.under(distance: Float): Float = if (firstVisibleItemIndex > 0) 1f else (firstVisibleItemScrollOffset / distance).coerceIn(0f, 1f)

/** What is scrolled under the bar at the top cannot be clicked there. */
private fun Modifier.keepsTheBarFree(list: LazyListState): Modifier = pointerInput(list) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Press || list.under(96.dp.toPx()) < 0.5f) continue
            event.changes.forEach { if (it.position.y < TopHeight.toPx()) it.consume() }
        }
    }
}

/** The title at the top: its art goes on behind the first row. [onKeys]: the keys are on its buttons. */
@Composable
private fun BigPicture(item: MetaPreview, vm: DeskHomeViewModel, kept: KeptFocus, onOpen: () -> Unit, onLibrary: () -> Unit, onKeys: () -> Unit) {
    val facts = vm.top?.takeIf { it.kind == item.kind && it.id == item.id } ?: remember(item) { topFacts(item, TitleCache.details(item.kind, item.id)) }
    val input = LocalInputModeManager.current
    val click by rememberUpdatedState(onOpen)
    val window = windowDp()
    val sizes = window.top
    var failed by remember(item.background) { mutableStateOf(false) }
    val art = item.background?.ifBlank { null }.takeIf { !failed }
    val channel = Kinds.hasLogo(item.kind)
    // (Not for the keys: Watch does the same.)
    Box(Modifier.fillMaxWidth().height(sizes.high).pointerInput(Unit) { detectTapGestures { click() } }.handOverLink()) {
        val wide = Modifier.align(Alignment.TopEnd).width(window.width.dp * 0.78f)
        TitleArt(art, Fade.Hero, BiasAlignment(0f, -0.4f), wide.wrapContentHeight(Alignment.Top, unbounded = true).height(sizes.art), onFailed = { failed = true })
        if (art == null && channel) LogoPicture(item, wide.fillMaxHeight().padding(top = TopHeight))
        Column(Modifier.align(Alignment.BottomStart).padding(start = PageSide, end = PageSide, bottom = 12.dp).widthIn(max = sizes.text)) {
            TitleName(facts.logo.takeIf { !channel }, item.name, sizes.logo, 180.dp, sizes.name, meanwhile = false)
            FactsLine(listOf(facts.year, facts.runtime, facts.genres.joinToString(", ")), size = 18, gap = 22.dp, Modifier.padding(top = if (facts.logo == null) 20.dp else 26.dp))
            WatchAndLibrary(
                item.kind, vm.inLibrary, vm.libraryBusy, onOpen, onLibrary,
                Modifier.padding(top = 26.dp).onFocusChanged { if (it.hasFocus && input.inputMode == InputMode.Keyboard) onKeys() }, watch = Modifier.keepsFocus(kept, "watch"),
            )
        }
    }
}

// ---- Continue watching --------------------------------------------------------------------------

/** A title in progress. [look]: null until it is known. [starting]: the video that is about to play. */
@Composable
private fun InProgress(item: LibraryItem, look: CardLook?, starting: State<String?>, onPlay: () -> Unit, onDetails: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val showDetails by rememberUpdatedState(onDetails)
    val remove by rememberUpdatedState(onRemove)
    val page = LocalPageMenu.current
    val menu = remember { { listOf(MenuLine("Open details") { showDetails() }, MenuLine("Remove from Continue watching") { remove() }) } }
    val plays = item.stoppedIn != null
    Column(
        modifier.menuKey { page.show(it, menu) }
            .clickable(source, indication = null, role = Role.Button, onClickLabel = if (plays) "Play ${item.name}" else "Open ${item.name}", onClick = onPlay)
            .rightClick { page.show(it, menu) }.handOverLink(),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).outlined(source).clip(PictureShape).background(Palette.Slate)) {
            if (look != null) Still(item, look)
            if (plays) Starting(item, starting)
            NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd))
        }
        WatchedLine(item.progress)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.name, style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (plays) episodeCode(item.season, item.episode)?.let { Text(it, style = DeskText.Body, color = Palette.TextDim, maxLines = 1) }
            }
            remainingText(item)?.let { Text(it, style = DeskText.Small, color = Palette.TextDim, maxLines = 1) }
        }
    }
}

@Composable
private fun Still(item: LibraryItem, look: CardLook) {
    if (!item.hasScenes) {
        TitlePicture(item.kind, item.poster, item.name, PosterShape.LANDSCAPE, Modifier.fillMaxSize(), showTitle = false)
        return
    }
    var at by remember(look.pictures) { mutableIntStateOf(0) }
    val picture = look.pictures.getOrNull(at)
    if (picture != null) AsyncImage(
        imageModel(picture), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.5f), onError = { at++ }, modifier = Modifier.fillMaxSize(),
    ) else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(kindIcon(item.kind), contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(32.dp))
    }
}

/** It was clicked, and the player is not there yet. */
@Composable
private fun Starting(item: LibraryItem, starting: State<String?>) {
    val waits by remember(item.stoppedIn) { derivedStateOf { starting.value != null && starting.value == item.stoppedIn } }
    if (waits) Box(Modifier.fillMaxSize().background(Palette.Ink.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(32.dp), color = Palette.Text, strokeWidth = 3.dp)
    }
}

/** Before anything is known: the page as shapes, where its parts will be. */
@Composable
private fun BlankDeskHome(sizes: TopSizes) {
    Column(
        Modifier.fillMaxSize().clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true).pulse(rememberPulse()).loading(), verticalArrangement = Arrangement.spacedBy(LinesGap),
    ) {
        Column(Modifier.height(sizes.high).padding(start = PageSide, bottom = 12.dp), verticalArrangement = Arrangement.Bottom) {
            Blank(Modifier.size(400.dp, 92.dp))
            BlankLine(DeskText.Body, 270.dp, Modifier.padding(top = 26.dp))
            Blank(Modifier.padding(top = 26.dp).size(134.dp, 54.dp))
        }
        BlankPictureLine(stills = true)
        BlankPictureLine()
    }
}
