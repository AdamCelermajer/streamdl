package dev.streamdl.app.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.discover.GridPlace
import dev.streamdl.app.ui.discover.PosterGrid
import dev.streamdl.app.ui.discover.ScrolledLine
import dev.streamdl.app.ui.discover.TitlePoster
import dev.streamdl.app.ui.discover.blankPosters
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.VideoLibrary

// The library on a computer: its titles, and at the top which of them and in what order.

/** What the filter is called where it is chosen. */
internal fun LibraryFilter.label(): String {
    val marks = if (watched == null) null else if (watched) "Watched" else "Not watched"
    return when {
        kind == null -> marks ?: EVERYTHING
        marks == null -> kindPlural(kind)
        else -> "${kindPlural(kind)}, ${marks.replaceFirstChar { it.lowercase() }}"
    }
}

private const val EVERYTHING = "Everything"

/** [episodes]: there are new ones to show. */
@Composable
internal fun DeskLibrary(
    app: AppViewModel, vm: LibraryViewModel, filterVm: LibraryFilterViewModel, episodes: Boolean, onOpen: (kind: String, id: String) -> Unit, onSignIn: () -> Unit, onNewEpisodes: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val user by app.user.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val chosen by filterVm.filter.collectAsStateWithLifecycle()
    val kinds = remember(state.items) { libraryKinds(state.items) }
    val filter = remember(chosen, kinds) { chosen.within(kinds) }
    val shown = remember(state.items, filter) { filter.of(state.items) }
    val grid = rememberLazyGridState()
    val place = rememberSaveable(saver = GridPlace.Saver) { GridPlace() }
    LaunchedEffect(grid) { app.tabReselected.collect { if (it == Routes.LIBRARY) grid.animateScrollToItem(0) } }
    // What was just watched comes first: at the top of the page it is in sight.
    DisposableEffect(shown) {
        if (!grid.canScrollBackward) grid.requestScrollToItem(0)
        onDispose { }
    }
    val change: (LibraryFilter) -> Unit = {
        filterVm.set(it)
        place.go(0)
        grid.requestScrollToItem(0)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 6.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text("Library", style = DeskText.Page, maxLines = 1, modifier = Modifier.weight(1f))
            if (episodes) DeskButton("New episodes", Modifier.height(32.dp), onClick = onNewEpisodes)
            if (state.items.size > 1) {
                Select(filter.label(), name = "Show") {
                    buildList {
                        add(MenuLine(EVERYTHING, chosen = filter.kind == null && filter.watched == null) { change(filter.copy(kind = null, watched = null)) })
                        if (kinds.size > 1) kinds.forEach { kind -> add(MenuLine(kindPlural(kind), chosen = filter.kind == kind) { change(filter.copy(kind = kind)) }) }
                        // With a type or without one; again takes it off.
                        for ((label, watched) in listOf("Not watched" to false, "Watched" to true)) {
                            add(MenuLine(label, chosen = filter.watched == watched, apart = !watched) { change(filter.copy(watched = if (filter.watched == watched) null else watched)) })
                        }
                    }
                }
                Select(filter.sort.label, name = "Order") { LibrarySort.entries.map { MenuLine(it.label, chosen = it == filter.sort) { change(filter.copy(sort = it)) } } }
            }
        }
        ScrolledLine(grid)
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.items.isEmpty() -> MessageBox(Icons.Rounded.CloudOff, "Could not load your library", detail = state.error, actionLabel = "Try again", onAction = vm::reload)
                state.items.isEmpty() && !state.loading ->
                    if (user == null) MessageBox(Icons.Rounded.VideoLibrary, "Your library is empty", actionLabel = "Sign in", onAction = onSignIn)
                    else MessageBox(Icons.Rounded.VideoLibrary, "Your library is empty")
                shown.isEmpty() && !state.loading -> MessageBox(Icons.Rounded.VideoLibrary, "Nothing here")
                else -> {
                    val light = rememberPulse(moving = state.loading)
                    val open: (Int) -> Unit = { index ->
                        val item = shown[index]
                        place.go(index)
                        TitleCache.tapped(item)
                        onOpen(item.kind, item.id)
                    }
                    PosterGrid(
                        shown, id = { it.id }, name = { it.name }, place, grid, marked = false, onClick = open, onOpen = open,
                        below = { if (state.loading && shown.isEmpty()) blankPosters(light) },
                    ) { item, ring, onClick ->
                        TitlePoster(item.poster, item.name, item.kind, item.posterShape, ring, onClick, progress = item.progress) { NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd)) }
                    }
                }
            }
        }
    }
}
