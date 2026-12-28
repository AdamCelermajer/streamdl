package dev.streamdl.app.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.asksAhead
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.discover.DeskHead
import dev.streamdl.app.ui.discover.GridPlace
import dev.streamdl.app.ui.discover.HeadSelect
import dev.streamdl.app.ui.discover.PosterGrid
import dev.streamdl.app.ui.discover.TitlePoster
import dev.streamdl.app.ui.discover.blankPosters
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.Ph

// The library on a computer: its titles, and at the top which of them and in what order.

/** What the filter is called where it is chosen. */
internal fun LibraryFilter.label(): String {
    val marks = if (watched == null) null else if (watched) "Watched" else "Not watched"
    return when {
        kind == null -> marks ?: EVERYTHING
        marks == null -> Kinds.label(kind)
        else -> "${Kinds.label(kind)}, ${marks.replaceFirstChar { it.lowercase() }}"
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
        DeskHead("Library", atEnd = { if (episodes) WordButton("New episodes", Ph.Clock, high = 44.dp, onClick = onNewEpisodes) }) {
            if (state.items.size > 1) {
                HeadSelect(filter.label(), name = "Show") {
                    buildList {
                        add(MenuLine(EVERYTHING, chosen = filter.kind == null && filter.watched == null) { change(filter.copy(kind = null, watched = null)) })
                        if (kinds.size > 1) kinds.forEach { kind -> add(MenuLine(Kinds.label(kind), chosen = filter.kind == kind) { change(filter.copy(kind = kind)) }) }
                        // With a type or without one; again takes it off.
                        for ((label, watched) in listOf("Not watched" to false, "Watched" to true)) {
                            add(MenuLine(label, chosen = filter.watched == watched, apart = !watched) { change(filter.copy(watched = if (filter.watched == watched) null else watched)) })
                        }
                    }
                }
                HeadSelect(filter.sort.label, name = "Order") { LibrarySort.entries.map { MenuLine(it.label, chosen = it == filter.sort) { change(filter.copy(sort = it)) } } }
            }
        }
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.items.isEmpty() -> MessageBox(Ph.Offline, "Could not load your library", detail = state.error, actionLabel = "Try again", onAction = vm::reload)
                state.items.isEmpty() && !state.loading ->
                    if (user == null) MessageBox(Ph.Library, "Your library is empty", actionLabel = "Sign in", onAction = onSignIn)
                    else MessageBox(Ph.Library, "Your library is empty")
                shown.isEmpty() && !state.loading -> MessageBox(Ph.Library, "Nothing here")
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
                        TitlePoster(item.poster, item.name, item.kind, item.posterShape, onClick, Modifier.asksAhead(item.kind, item.id), ring, watched = item.progress) { NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd)) }
                    }
                }
            }
        }
    }
}
