package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DiscoverCatalog
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.discover.DiscoverViewModel
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Stage
import kotlinx.coroutines.launch

private const val ACROSS = 5
private val RowHeight = 140.dp
private val TileBetween = 22.dp

/** Whether a kind of title is a channel one watches. */
internal fun isTelevision(kind: String): Boolean = Kinds.isOnAir(kind) && !Kinds.isForListening(kind)

/**
 * The channels. In the first row the one the remote is on has the large window above; from the second on the rows take the
 * whole page, fifteen channels at a time.
 */
@Composable
fun TvLive(vm: DiscoverViewModel, onOpen: (kind: String, id: String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.open() }
    val grid = rememberLazyGridState()
    // (Of the list that is there. For a moment after a choice it is still the last one: what the remote is put on there goes with it.)
    val remote = rememberRemotePlace(state.lists)
    var row by rememberSaveable { mutableIntStateOf(0) }
    val spotlight = rememberSpotlight(state.items.firstOrNull()?.front(), if (row > 0 || state.items.isEmpty()) Plan.Dark else Plan.Live)
    LaunchedEffect(state.genre, state.catalog) {
        spotlight.wanted = null
        row = 0
    }
    LaunchedEffect(state.loading) { if (state.loading) grid.scrollToItem(0) }
    val groups = remember(state.catalog) { state.catalog?.genres.orEmpty().distinct() }
    // The line above the channels: the lists, and the groups of the one that is shown.
    val line = groups.isNotEmpty() || state.catalogs.size > 1
    val lower = if (line) 228f else 218f
    val low by animateFloatAsState(if (row > 0) 0f else lower, spring(1f, 500f))
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    if (row > 0) MenuBackHandler {
        scope.launch {
            grid.scrollToItem(0)
            row = 0
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
    }
    if (state.ready && state.catalog == null) return MessageBox(House.live, "No channels", detail = state.error ?: "Addons bring the channels.", actionLabel = "Try again".takeIf { state.error != null }, onAction = vm::retry)
    CompositionLocalProvider(LocalSpotlight provides spotlight) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationY = low.dp.toPx() }.padding(top = if (line) 108.dp else 78.dp).clipToBounds()) {
                // The groups and the other addons stay within reach.
                if (state.error != null && state.items.isEmpty() && !state.loading) MessageBox(House.offline, "Could not load the channels", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
                else if (state.items.isEmpty()) BlankChannels(state.loading || !state.ready)
                // One row above the remote's and one below it, where there are any.
                else FromTop(10.dp + RowHeight) {
                    LazyVerticalGrid(
                        GridCells.Fixed(ACROSS), Modifier.fillMaxSize(), grid, contentPadding = PaddingValues(start = TvSide, end = TvSide, top = 10.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(TileBetween),
                    ) {
                        itemsIndexed(state.items, key = { _, item -> item.id }, contentType = { _, _ -> "channel" }) { i, item ->
                            val front = remember(item, state.genre) { item.front().let { if (it.facts.isEmpty()) it.copy(facts = listOfNotNull(state.genre)) else it } }
                            Box(Modifier.height(RowHeight)) {
                                ChannelTile(
                                    front, {
                                        TitleCache.tapped(item)
                                        onOpen(item.kind, item.id)
                                    },
                                    (if (i == 0) Modifier.focusRequester(first) else Modifier).remotePlace(remote, item.id, first = i == 0).onFocusChanged { if (it.hasFocus) row = i / ACROSS }, inRow = false,
                                )
                            }
                        }
                        if (state.hasMore || state.loadingMore) item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                            LaunchedEffect(state.nextSkip, state.items.size) { vm.loadMore() }
                            Spacer(Modifier.height(RowHeight))
                        } else if (state.error != null) item(key = "retry", span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.height(RowHeight), contentAlignment = Alignment.TopStart) { Button(vm::retry) { Text("Load more channels", maxLines = 1) } }
                        }
                    }
                }
            }
            val catalogs = state.catalogs
            val name = remember(catalogs) { listNames(catalogs) }
            Row(Modifier.graphicsLayer { translationY = low.dp.toPx() * 222f / 228f }.padding(top = 68.dp).height(36.dp).fillMaxWidth().underWords(), verticalAlignment = Alignment.CenterVertically) {
                // First, not behind the groups: an addon can have a list for every country.
                if (catalogs.size > 1) TvPick("Channels from", state.catalog?.let(name).orEmpty(), catalogs, name, { it == state.catalog }, vm::selectCatalog, Modifier.padding(start = TvSide))
                if (groups.isNotEmpty()) Box(Modifier.weight(1f)) {
                    val all = if (state.catalog?.genreRequired == true) groups else listOf<String?>(null) + groups
                    TvStrip(all, { it ?: "All" }, { it == state.genre }, { group -> if (group != state.genre) vm.selectGenre(group ?: state.genre!!) }, side = if (catalogs.size > 1) 10.dp else TvSide - 12.dp)
                }
            }
        }
    }
}

/** The lit window ends behind the line of words: they are read on the dark of the room. */
private fun Modifier.underWords(): Modifier = drawBehind {
    // (It ends before the mark of the remote on the first channels.)
    val above = 44.dp.toPx()
    val below = 14.dp.toPx()
    drawRect(Brush.verticalGradient(*UnderWords, startY = -above, endY = size.height + below), Offset(0f, -above), Size(size.width, above + size.height + below))
}

private val UnderWords = arrayOf(0f to 0f, 0.13f to 0.12f, 0.27f to 0.45f, 0.4f to 0.88f, 0.5f to 1f, 0.8f to 1f, 1f to 0f).map { (at, room) -> at to Stage.Room.copy(alpha = room) }.toTypedArray()

/** What a list is called: "France", and where the lists are of several addons "France, IPTV". */
internal fun listNames(catalogs: List<DiscoverCatalog>): (DiscoverCatalog) -> String {
    val oneAddon = catalogs.distinctBy { it.addonUrl }.size < 2
    return { catalog ->
        val own = catalog.name.takeIf { it.isNotBlank() && it != catalog.catalogId }
        listOfNotNull(own, catalog.addonName.takeIf { it.isNotBlank() && (own == null || !oneAddon) }).distinct().joinToString(", ").ifBlank { catalog.catalogId }
    }
}

@Composable
private fun BlankChannels(waiting: Boolean) {
    if (!waiting) return Text("No channels in this group.", Modifier.padding(start = TvSide, top = 12.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Mid)
    Row(Modifier.padding(start = TvSide, top = 10.dp).pulse(rememberPulse()).loading(), horizontalArrangement = Arrangement.spacedBy(TileBetween)) { repeat(ACROSS) { Blank(Modifier.size(ChannelWidth, ChannelHeight)) } }
}
