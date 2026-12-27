package dev.streamdl.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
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
import dev.streamdl.app.ui.common.BlankPoster
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.NoPicture
import dev.streamdl.app.ui.common.PosterCard
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.kindIcon
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskLight
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.KeptFocus
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Prose
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.TopHeight
import dev.streamdl.app.ui.desk.forgetsFocus
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.keepsFocus
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.rememberKeptFocus
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Home on a computer: a large picture up to the window's edge, what goes on from where it stopped with one
// click, and the rows of the addons, each on one line. (By touch: HomeScreen.kt.)

private val CardGap = 16.dp
private val PosterGap = 14.dp

/** How wide a card and a poster are, so that whole ones fill a line. */
private class Widths(val card: Dp, val poster: Dp)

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

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val window = windowDp()
        val room = constraints.maxWidth
        val widths = remember(room, window.width, density) {
            with(density) {
                fun cell(least: Dp, gap: Dp) = cellWidth(room - 2 * PageSide.roundToPx(), least.roundToPx(), gap.roundToPx()).toDp()
                Widths(card = cell(228.dp, CardGap), poster = cell((window.width * 0.08f).coerceIn(120f, 170f).dp, PosterGap))
            }
        }
        KeepsItsRow(list, "${window.width}x${window.height}")
        if (state.loading || (reconnecting && state.rows.isEmpty())) {
            BlankDeskHome(widths)
            return@BoxWithConstraints
        }
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { home.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.rows.isEmpty() -> Message {
                    if (!online) MessageBox(Icons.Rounded.CloudOff, "You are offline", actionLabel = "Open downloads", onAction = onOpenDownloads)
                    else MessageBox(Icons.Rounded.CloudOff, "Could not load the catalog", detail = state.error, actionLabel = "Try again", onAction = home::load)
                }
                state.rows.isEmpty() && state.continueWatching.isEmpty() -> Message {
                    MessageBox(Icons.Rounded.Extension, "Nothing to show yet", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
                }
                else -> Rows(app, vm, streams, state, online, list, kept, widths, onOpen, onSeeAll)
            }
        }
    }
}

/** What is started here goes to the player only while this page is in front, as on a title's page. */
@Composable
private fun PlaysWhileInFront(streams: StreamsViewModel) {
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
    app: AppViewModel, vm: DeskHomeViewModel, streams: StreamsViewModel, state: HomeState, online: Boolean, list: LazyListState, kept: KeptFocus, widths: Widths,
    onOpen: (kind: String, id: String) -> Unit, onSeeAll: (DiscoverQuery) -> Unit,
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
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberBelowTheBar()) {
        LazyColumn(
            Modifier.fillMaxSize().forgetsFocus(kept).scrolls(list).goesUnderTheBar(list), state = list,
            contentPadding = PaddingValues(top = if (state.featured == null) TopHeight - 16.dp else 0.dp, bottom = 32.dp),
        ) {
            state.featured?.let { featured ->
                item(key = "featured", contentType = "featured") {
                    LaunchedEffect(featured.kind, featured.id, online) { vm.show(featured) }
                    BigPicture(featured, vm, kept, onOpen = { open(featured) }, onLibrary = { vm.toggleLibrary(app::say) }, onKeys = { scope.launch { list.animateScrollToItem(0) } })
                }
            }
            if (state.continueWatching.isNotEmpty()) item(key = "continue", contentType = "continue") {
                Line("Continue watching", sideways, kept) {
                    SideRow(
                        Modifier.padding(horizontal = PageSide), rememberNewestFirst(state.continueWatching.first().id), PaddingValues(0.dp), CardGap, pictures = widths.card * 9 / 16,
                    ) {
                        items(state.continueWatching, key = { it.id }, contentType = { "card" }) { item ->
                            LaunchedEffect(item.id, item.stoppedIn, online) { vm.find(item) }
                            WideCard(item, vm.look(item), starting, { play(item) }, { details(item) }, { app.dismissContinueWatching(item) }, Modifier.keepsFocus(kept, "continue ${item.id}").width(widths.card))
                        }
                    }
                }
            }
            items(state.rows, key = { it.id }, contentType = { "row" }) { row ->
                val wide = row.items.firstOrNull()?.posterShape == PosterShape.LANDSCAPE
                Line(row.title, sideways, kept, onAll = row.discover?.let { query -> { onSeeAll(query) } }) {
                    SideRow(Modifier.padding(horizontal = PageSide), contentPadding = PaddingValues(0.dp), spacing = PosterGap, pictures = if (wide) widths.card * 9 / 16 else widths.poster * 1.5f) {
                        items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
                            PosterCard(item, width = if (item.posterShape == PosterShape.LANDSCAPE) widths.card else widths.poster, onClick = { open(item) }, modifier = Modifier.keepsFocus(kept, "${row.id} ${item.id}"))
                        }
                    }
                }
            }
            if (state.filling) item(key = "filling", contentType = "filling") {
                Box(Modifier.pulse(rememberPulse()).loading()) { BlankLineOfPosters(widths.poster) }
            }
        }
    }
}

/** What the keys go to is shown below the bar at the top, with the heading of its row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberBelowTheBar(): BringIntoViewSpec {
    val density = LocalDensity.current
    return remember(density) {
        val top = with(density) { (TopHeight + 44.dp).toPx() }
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

/** The bar at the top has no colour of its own: what is scrolled under it is covered, and cannot be clicked there. Only drawn. */
private fun Modifier.goesUnderTheBar(list: LazyListState): Modifier = drawWithContent {
    drawContent()
    val covered = list.under(96.dp.toPx())
    if (covered == 0f) return@drawWithContent
    val height = TopHeight.toPx()
    drawRect(Palette.Ink, size = Size(size.width, height), alpha = covered)
    drawRect(Palette.Line, topLeft = Offset(0f, height), size = Size(size.width, 1.dp.toPx()), alpha = covered)
}.pointerInput(list) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Press || list.under(96.dp.toPx()) < 0.5f) continue
            event.changes.forEach { if (it.position.y < TopHeight.toPx()) it.consume() }
        }
    }
}

/** A row with its heading. [onAll]: all of it, on a page of its own. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Line(title: String, sideways: BringIntoViewSpec, kept: KeptFocus, onAll: (() -> Unit)? = null, row: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 26.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 8.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = DeskText.Head, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).alignByBaseline().semantics { heading() })
            if (onAll != null) {
                val source = remember { MutableInteractionSource() }
                val over by source.collectIsHoveredAsState()
                Text(
                    "See all", style = DeskText.Under, color = if (over) Palette.Text else Palette.TextDim, maxLines = 1,
                    modifier = Modifier.alignByBaseline().keepsFocus(kept, "all of $title").press(5.dp, label = "See all of $title", source = source, onClick = onAll).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides sideways, content = row)
    }
}

// ---- The big picture ----------------------------------------------------------------------------

@Composable
private fun pictureHeight(): Dp = (windowDp().height * 0.49f).coerceIn(350f, 640f).dp

private val NameText = TextStyle(fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)

/** [onKeys]: the keys are on its buttons. */
@Composable
private fun BigPicture(item: MetaPreview, vm: DeskHomeViewModel, kept: KeptFocus, onOpen: () -> Unit, onLibrary: () -> Unit, onKeys: () -> Unit) {
    val facts = vm.top?.takeIf { it.kind == item.kind && it.id == item.id } ?: remember(item) { topFacts(item, TitleCache.details(item.kind, item.id)) }
    val input = LocalInputModeManager.current
    val click by rememberUpdatedState(onOpen)
    Box(
        // (Not for the keys: Watch does the same.)
        Modifier.fillMaxWidth().heightIn(min = pictureHeight()).clipToBounds().pointerInput(Unit) { detectTapGestures { click() } }.handOverLink(),
        contentAlignment = Alignment.BottomStart,
    ) {
        Backdrop(item, Modifier.matchParentSize())
        Column(Modifier.padding(start = PageSide, end = PageSide, top = TopHeight + 8.dp, bottom = 18.dp).widthIn(max = 440.dp)) {
            Name(facts.logo.takeIf { !Kinds.hasLogo(item.kind) }, item.name)
            Facts(facts)
            facts.description?.let {
                Text(it, style = DeskText.Body, color = Prose, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            }
            Row(
                Modifier.padding(top = 18.dp).onFocusChanged { if (it.hasFocus && input.inputMode == InputMode.Keyboard) onKeys() },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DeskButton(if (Kinds.isSoundOnly(item.kind)) "Listen" else "Watch", Modifier.keepsFocus(kept, "watch"), icon = Icons.Rounded.PlayArrow, main = true, onClick = onOpen)
                val inLibrary = vm.inLibrary
                DeskButton(
                    "Library", Modifier.semantics { if (inLibrary != null) stateDescription = if (inLibrary) "In your library" else "Not in your library" },
                    icon = if (inLibrary == true) Icons.Rounded.Check else Icons.Rounded.Add, busy = vm.libraryBusy, onClick = onLibrary,
                )
            }
        }
    }
}

/** Asked for at the size it is shown in, and dark where there is text on it. */
@Composable
private fun Backdrop(item: MetaPreview, modifier: Modifier) {
    val source = item.background?.takeIf { it.isNotBlank() }
    var failed by remember(source) { mutableStateOf(false) }
    Box(modifier) {
        when {
            source != null && !failed -> AsyncImage(
                imageModel(source), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.52f), onError = { failed = true }, modifier = Modifier.fillMaxSize(),
            )
            Kinds.hasLogo(item.kind) -> WidePicture(item.kind, null, item.poster ?: item.logo, item.name, Modifier.fillMaxSize())
            // (A poster cut to this shape shows next to nothing.)
            else -> NoPicture(Modifier.fillMaxSize())
        }
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val ink = Palette.Ink
                val clear = ink.copy(alpha = 0f)
                val left = Brush.horizontalGradient(0f to ink.copy(alpha = 0.9f), 0.32f to ink.copy(alpha = 0.63f), 0.62f to clear)
                val below = Brush.verticalGradient(0.62f to clear, 1f to ink)
                val top = Brush.verticalGradient(0f to ink.copy(alpha = 0.67f), 1f to clear, endY = 80.dp.toPx())
                onDrawBehind {
                    drawRect(left)
                    drawRect(below)
                    drawRect(top, size = Size(size.width, 80.dp.toPx()))
                }
            },
        )
    }
}

/** The title's own lettering, or its name. */
@Composable
private fun Name(logo: String?, name: String) {
    var failed by remember(logo) { mutableStateOf(logo.isNullOrBlank()) }
    if (failed) Text(name, style = NameText, color = Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
    else AsyncImage(
        imageModel(logo), contentDescription = name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, onError = { failed = true },
        modifier = Modifier.padding(bottom = 14.dp).widthIn(max = 320.dp).fillMaxWidth().height(96.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(facts: TopFacts) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp), maxLines = 2) {
        listOfNotNull(facts.year, facts.runtime, facts.genres.joinToString(", ")).filter { it.isNotBlank() }.forEach {
            Text(it, style = DeskText.Body, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!facts.rating.isNullOrBlank()) Text(
            buildAnnotatedString {
                append("IMDb ")
                withStyle(SpanStyle(color = Palette.Text, fontWeight = FontWeight.SemiBold)) { append(facts.rating) }
            },
            style = DeskText.Body, color = Palette.TextDim, maxLines = 1,
        )
    }
}

// ---- Continue watching --------------------------------------------------------------------------

/** The key beside the right Ctrl. Compose has no name for it on a computer ([Key.Menu] is another): 525 is Java's VK_CONTEXT_MENU. */
private val Key.isMenu: Boolean get() = keyCode.toInt() == 525

/** A title in progress. [look]: null until it is known. [starting]: the video that is about to play. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WideCard(item: LibraryItem, look: CardLook?, starting: State<String?>, onPlay: () -> Unit, onDetails: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val showDetails by rememberUpdatedState(onDetails)
    val remove by rememberUpdatedState(onRemove)
    val menu = rememberRowMenu(remember { listOf(RowAction("Open details") { showDetails() }, RowAction("Remove from Continue watching") { remove() }) })
    val plays = item.stoppedIn != null
    Column(
        modifier.onKeyEvent {
            val asks = it.type == KeyEventType.KeyDown && (it.key.isMenu || (it.key == Key.F10 && it.isShiftPressed))
            if (asks) menu.open()
            asks
        }.combinedClickable(
            source, indication = null, role = Role.Button, onClickLabel = if (plays) "Play ${item.name}" else "Open ${item.name}",
            onLongClickLabel = "More", onLongClick = { menu.open() }, onClick = onPlay,
        ).rightClick { menu.open(it) }.handOverLink(),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(7.dp)).background(Palette.Slate).indication(source, DeskLight(7.dp))) {
            if (look != null) CardPicture(item, look)
            if (plays) PlayMark(item, source, starting)
            ThinProgress(item.progress, Modifier.align(Alignment.BottomCenter), height = 4.dp)
            NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd))
            RowMenuPopup(menu)
        }
        Row(Modifier.fillMaxWidth().padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(item.name, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (plays) episodeCode(item.season, item.episode)?.let { Text(it, style = DeskText.Body, color = Palette.Text, maxLines = 1) }
            }
            remainingText(item)?.let { Text(it, style = DeskText.Body, color = Palette.TextFaint, maxLines = 1) }
        }
    }
}

@Composable
private fun CardPicture(item: LibraryItem, look: CardLook) {
    if (!item.hasScenes) {
        TitlePicture(item.kind, item.poster, item.name, PosterShape.LANDSCAPE, Modifier.fillMaxSize(), showTitle = false)
        return
    }
    var at by remember(look.pictures) { mutableIntStateOf(0) }
    val picture = look.pictures.getOrNull(at)
    if (picture != null) AsyncImage(
        imageModel(picture), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.6f), onError = { at++ }, modifier = Modifier.fillMaxSize(),
    ) else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(kindIcon(item.kind), contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(32.dp))
    }
}

/** Under the mouse, or where the keys are: a click plays. */
@Composable
private fun PlayMark(item: LibraryItem, source: MutableInteractionSource, starting: State<String?>) {
    val over by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val waits by remember(item.stoppedIn) { derivedStateOf { starting.value != null && starting.value == item.stoppedIn } }
    if (!over && !waits && !(focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard)) return
    Box(Modifier.fillMaxSize().background(Color(0x77080706)), contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Palette.Amber), contentAlignment = Alignment.Center) {
            val ink = MaterialTheme.colorScheme.onPrimary
            if (waits) CircularProgressIndicator(Modifier.size(22.dp), color = ink, strokeWidth = 2.dp)
            else Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = ink, modifier = Modifier.size(26.dp))
        }
    }
}

// ---- Before anything is known -------------------------------------------------------------------

/** The page as shapes, where its parts will be. */
@Composable
private fun BlankDeskHome(widths: Widths) {
    Column(Modifier.fillMaxSize().clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true).pulse(rememberPulse()).loading()) {
        Box(Modifier.fillMaxWidth().height(pictureHeight()).background(Brush.verticalGradient(listOf(Palette.Slate, Palette.Ink))), contentAlignment = Alignment.BottomStart) {
            Column(Modifier.padding(start = PageSide, bottom = 18.dp)) {
                BlankLine(NameText, 300.dp)
                BlankLine(DeskText.Body, 240.dp, Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { repeat(2) { Blank(Modifier.size(96.dp, 36.dp)) } }
            }
        }
        repeat(3) { BlankLineOfPosters(widths.poster) }
    }
}

@Composable
private fun BlankLineOfPosters(width: Dp) {
    Column(Modifier.fillMaxWidth().padding(top = 26.dp)) {
        BlankLine(DeskText.Head, 150.dp, Modifier.padding(start = PageSide, bottom = 10.dp))
        Row(
            Modifier.padding(horizontal = PageSide).fillMaxWidth().clipToBounds().wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(PosterGap),
        ) { repeat(14) { Column(Modifier.width(width)) { BlankPoster() } } }
    }
}
