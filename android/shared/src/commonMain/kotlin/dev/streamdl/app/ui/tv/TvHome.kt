package dev.streamdl.app.ui.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.LocalPlatformContext
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.RemotePlace
import dev.streamdl.app.ui.common.RemoteStays
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowAhead
import dev.streamdl.app.ui.common.Titled
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.home.HomeState
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.poster
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The row the remote is on has its heading here, under the title and its words. */
internal val RowsTop = 275.dp

/** Above this no row is seen: one that leaves would cross the description. */
private val RowsEnd = 270.dp

@Composable
internal fun RowHeading(text: String, below: Dp) =
    Text(text, Modifier.padding(start = TvSide, end = TvSide, bottom = below).height(28.dp), style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** How a row stands there, [y] dp from where the one with the remote is: what has passed is gone, what is to come is dim. */
internal fun rowAlpha(y: Float): Float = if (y < 0) (1 + y / 34f).coerceAtLeast(0f) else 1f - 0.5f * (y / 150f).coerceAtMost(1f)

private fun LazyListState.offsetOf(key: Any): Int? = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset

/** A row of [list], as bright as its place says. */
internal fun Modifier.dimmedIn(list: LazyListState, key: Any): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.ModulateAlpha
    alpha = list.offsetOf(key)?.let { rowAlpha(it / density) } ?: 1f
}

/** The title the remote is on has the screen; the rows pass below it, one at a time. */
@Composable
internal fun TvHome(state: HomeState, list: LazyListState, remote: RemotePlace, goingOn: GoingOn, onOpen: (kind: String, id: String) -> Unit, onSeeAll: (DiscoverQuery) -> Unit, onRemove: (LibraryItem) -> Unit) {
    val going = remember(state.continueWatching, state.rows) {
        val known = state.rows.flatMap { it.items }.associateBy { it.id }
        state.continueWatching.map { it to it.front(known[it.id]) }
    }
    val spotlight = rememberSpotlight(going.firstOrNull()?.second ?: state.rows.firstOrNull()?.items?.firstOrNull()?.front())
    val top = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val below by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 60 } }
    val front = LocalInFront.current
    LaunchedEffect(below, front) { if (front) Scene.menu = !below }
    DisposableEffect(Unit) { onDispose { Scene.menu = true } }
    // Back goes to the first row, and only from there out of the app.
    if (below) MenuBackHandler {
        scope.launch {
            list.scrollToItem(0)
            withFrameNanos { }
            runCatching { top.requestFocus() }
        }
    }
    // The addons answer in no order. A row that comes in above the others takes the remote, unless somebody has used it.
    val first = if (going.isNotEmpty()) "continue" else state.rows.firstOrNull()?.id
    val opened = rememberSaveable { Scene.presses }
    var before by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(first) {
        val moved = before != null && before != first
        before = first
        if (!moved || first == null || Scene.presses != opened) return@LaunchedEffect
        list.scrollToItem(0)
        withFrameNanos { }
        runCatching { top.requestFocus() }
    }
    RemoteStays(remote, remember(going) { going.map { "continue:${it.first.id}" } }, orElse = state.rows.firstOrNull()?.let { row -> row.items.firstOrNull()?.let { "${row.id}:${it.id}" } })
    CompositionLocalProvider(LocalSpotlight provides spotlight) {
        TvRows(list) {
                if (going.isNotEmpty()) item(key = "continue", contentType = "continue") {
                    Titled(Modifier.dimmedIn(list, "continue")) {
                        RowHeading("Continue watching", 21.dp)
                        val across = rememberRowPlace()
                        LazyRow(Modifier.focusRequester(top).focusRestorer(), across, contentPadding = PaddingValues(start = TvSide, end = TvSide, bottom = 30.dp), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                            itemsIndexed(going, key = { _, it -> it.first.id }, contentType = { _, _ -> "going" }) { at, (item, front) ->
                                val open = {
                                    TitleCache.tapped(item)
                                    onOpen(item.kind, item.id)
                                }
                                val menu = rememberRowMenu(remember(item) { listOf(RowAction("Open details", icon = House.info, run = open), RowAction("Remove from Continue watching", icon = House.close) { onRemove(item) }) }, item.name, front.facts)
                                val place = Modifier.passedIn(across, item.id).remotePlace(remote, "continue:${item.id}", first = item === going.first().first)
                                val dimmed = rememberDimmed(list, "continue", across, item.id)
                                if (front.onAir) TvTile(front, item.posterShape, open, place, width = PosterWidth, menu = menu)
                                else GoingTile(front, remember(item) { item.episodeStill() }, item.progress, item.newEpisodes, menu, { goingOn.press(item) }, place, near = { going.around(at).map { it.second } }, dimmed = { dimmed.value }, starting = { goingOn.starting == item.id })
                            }
                        }
                    }
                }
                items(state.rows, key = { it.id }, contentType = { "row" }) { row -> TitleRow(row, list, remote, top.takeIf { going.isEmpty() && row === state.rows.first() }, onOpen, onSeeAll) }
        }
    }
}

/** The rows of a page: the one with the remote stands under the title, and those before it are gone. */
@Composable
internal fun TvRows(list: LazyListState, content: LazyListScope.() -> Unit) = Box(Modifier.fillMaxSize().padding(top = RowsEnd).clipToBounds()) {
    FromTop(RowsTop - RowsEnd) { LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = RowsTop - RowsEnd, bottom = 36.dp), content = content) }
}

/** The place in a row. All of it that is seen is made ready before the remote comes down to it: else it is made in one frame. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberRowPlace(): LazyListState = rememberLazyListState(prefetchStrategy = remember { LazyListPrefetchStrategy(8) })

/** What has left a row to the left is still there, but no longer meant. */
@Composable
internal fun Modifier.passedIn(row: LazyListState, key: Any): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.ModulateAlpha
    val at = row.offsetOf(key) ?: 0
    alpha = (1f + 0.6f * at / 60.dp.toPx()).coerceIn(0.4f, 1f)
}

/**
 * The tile [key] in a [row] of [list] is not as bright as it can be ([dimmedIn], [passedIn]). Each painting in it is seen through by
 * itself then, not the tile as a whole: that costs next to nothing, but the ground under a picture belongs to how it looks.
 */
@Composable
private fun rememberDimmed(list: LazyListState, row: Any, across: LazyListState, key: Any): State<Boolean> = remember(list, row, across, key) {
    // (One pixel off is less than a hundredth of the light: that is not seen.)
    derivedStateOf { (list.offsetOf(row) ?: 0) !in 0..1 || (across.offsetOf(key) ?: 0) < -1 }
}

/** The one [at] a place with the two on each side of it: where the remote goes next. */
internal fun <T> List<T>.around(at: Int): List<T> = subList((at - 2).coerceIn(0, size), (at + 3).coerceIn(0, size))

/** A row of titles. [top]: it is the first of the page. */
@Composable
internal fun TitleRow(row: CatalogRow, list: LazyListState, remote: RemotePlace, top: FocusRequester?, onOpen: (kind: String, id: String) -> Unit, onSeeAll: ((DiscoverQuery) -> Unit)? = null, takesRemote: Boolean = true) {
    val channels = row.items.firstOrNull()?.let { Kinds.hasLogo(it.kind) && !Kinds.isForListening(it.kind) } == true
    Titled(Modifier.dimmedIn(list, row.id)) {
        RowHeading(row.title, if (channels) 21.dp else 17.dp)
        val across = rememberRowPlace()
        val context = LocalPlatformContext.current
        val density = LocalDensity.current
        if (!channels) RowAhead(across, row.items.size) { at -> row.items.getOrNull(at)?.let { posterOf(it, context, density) } }
        // The remote comes down to its first title.
        val begins = row.items.firstOrNull()
        val spotlight = LocalSpotlight.current
        LaunchedEffect(begins?.id) {
            delay(NEAR_MS)
            if (begins != null) spotlight?.makeReady(context, listOf(begins.front()))
        }
        LazyRow(
            (if (top != null) Modifier.focusRequester(top) else Modifier).focusRestorer(), across, contentPadding = PaddingValues(start = TvSide, end = TvSide, bottom = if (channels) 30.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (channels) TileGap else 14.dp),
        ) {
            itemsIndexed(row.items, key = { _, it -> it.id }, contentType = { _, _ -> "poster" }) { at, item ->
                val dimmed = rememberDimmed(list, row.id, across, item.id)
                TvTile(
                    remember(item) { item.front() }, item.posterShape, width = PosterWidth, asText = remember(item) { item.showsAsText() },
                    onClick = {
                        TitleCache.tapped(item)
                        onOpen(item.kind, item.id)
                    },
                    modifier = Modifier.passedIn(across, item.id).remotePlace(remote, "${row.id}:${item.id}", first = takesRemote && top != null && item === row.items.first()),
                    near = { row.items.around(at).map { it.front() } }, dimmed = { dimmed.value },
                )
            }
            val query = row.discover
            if (query != null && onSeeAll != null) item(key = "more", contentType = "more") {
                val shape = row.items.lastOrNull()?.let { Kinds.shape(it.kind, it.posterShape) } ?: PosterShape.POSTER
                TvMore("See all", if (channels) PosterShape.LANDSCAPE else shape, onClick = { onSeeAll(query) })
            }
        }
    }
}

/** Before anything is known: a title and a row as shapes, where they will be. */
@Composable
internal fun TvBlankHome() {
    Show(null, Plan.Home)
    Box(Modifier.fillMaxSize().pulse(rememberPulse()).loading()) {
        Column(Modifier.height(255.dp).padding(start = TvSide), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            Blank(Modifier.size(280.dp, 64.dp))
            Blank(Modifier.size(170.dp, 16.dp))
            Blank(Modifier.size(340.dp, 36.dp))
        }
        Row(Modifier.padding(start = TvSide, top = RowsTop + 45.dp), horizontalArrangement = Arrangement.spacedBy(TileGap)) { repeat(7) { Blank(Modifier.size(PosterWidth, 168.dp)) } }
    }
}
