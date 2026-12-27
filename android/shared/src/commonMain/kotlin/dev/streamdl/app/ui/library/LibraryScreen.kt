package dev.streamdl.app.ui.library

import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.posterCells
import dev.streamdl.app.ui.desk.scrolls
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.common.PullableMessage
import dev.streamdl.app.ui.common.PosterTile
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.episodes.NewEpisodesRow
import dev.streamdl.app.ui.episodes.NewEpisodesViewModel
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.episodes.hasCards
import dev.streamdl.app.ui.home.ContinueRow
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryState(
    val loading: Boolean = true,
    val items: List<LibraryItem> = emptyList(),
    val continueWatching: List<LibraryItem> = emptyList(),
    /** The last load failed (shown only when there is nothing to show instead). */
    val error: String? = null,
    /** A pull-to-refresh is running (account sync, then the library). */
    val refreshing: Boolean = false,
)

class LibraryViewModel : ViewModel() {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state

    init {
        viewModelScope.launch {
            val core = try {
                CoreProvider.await()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = LibraryState(loading = false)
                return@launch
            }
            core.events.onSubscription { load() }.collect { event ->
                if (event is CoreEvent.LibraryChanged || event is CoreEvent.AccountChanged) load()
            }
        }
    }

    private suspend fun load() {
        try {
            val core = CoreProvider.await()
            val (items, continueWatching) = withContext(ioDispatcher) {
                core.library().distinctBy { it.id } to core.continueWatching().distinctBy { it.id }
            }
            _state.update { it.copy(loading = false, items = items, continueWatching = continueWatching, error = null) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update { it.copy(loading = false, error = t.userMessage()) }
        }
    }

    fun reload() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch { load() }
    }

    /**
     * Pull-to-refresh: pulls the library and watch progress from the account when signed in and
     * [online], then reads the library again. [onError] gets a failed sync's reason.
     */
    fun refresh(online: Boolean, onError: (String) -> Unit) {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                if (online) {
                    try {
                        CoreProvider.await().sync()
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        onError(t.userMessage())
                    }
                }
                load()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    app: AppViewModel,
    onOpen: (kind: String, id: String) -> Unit,
    onSignIn: () -> Unit,
    onNewEpisodes: () -> Unit = {},
    vm: LibraryViewModel = viewModel { LibraryViewModel() },
    episodesVm: NewEpisodesViewModel = viewModel { NewEpisodesViewModel() },
    filterVm: LibraryFilterViewModel = viewModel { LibraryFilterViewModel() },
) {
    val episodes by episodesVm.state.collectAsStateWithLifecycle()
    val hasEpisodes = remember(episodes.episodes) { episodes.hasCards() }
    if (LocalDesk.current != null) return DeskLibrary(app, vm, filterVm, hasEpisodes, onOpen, onSignIn, onNewEpisodes)
    val state by vm.state.collectAsStateWithLifecycle()
    val user by app.user.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val chosen by filterVm.filter.collectAsStateWithLifecycle()
    val kinds = remember(state.items) { libraryKinds(state.items) }
    val filter = remember(chosen, kinds) { chosen.within(kinds) }
    val shown = remember(state.items, filter) { filter.of(state.items) }

    val gridState = rememberLazyGridState()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Library")
        if (state.loading) {
            LoadingBox()
            return@Column
        }
        // Pulling down brings the library and watch progress of the account up to date.
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(online, app::say) }, modifier = Modifier.fillMaxSize()) {
            when {
                state.error != null && state.items.isEmpty() && state.continueWatching.isEmpty() -> {
                    PullableMessage(Icons.Rounded.CloudOff, "Could not load your library", detail = state.error, actionLabel = "Try again", onAction = vm::reload)
                }
                state.items.isEmpty() && state.continueWatching.isEmpty() -> {
                    if (user == null) {
                        PullableMessage(
                            Icons.Rounded.VideoLibrary, "Your library is empty",
                            actionLabel = "Sign in", onAction = onSignIn,
                        )
                    } else {
                        PullableMessage(Icons.Rounded.VideoLibrary, "Your library is empty")
                    }
                }
                else -> LazyVerticalGrid(
                    columns = posterCells(),
                    modifier = Modifier.fillMaxSize().scrolls(gridState),
                    state = gridState,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (state.continueWatching.isNotEmpty()) {
                        item(key = "continue", span = { GridItemSpan(maxLineSpan) }, contentType = "continue") {
                            Column(Modifier.edgeToEdge()) {
                                Text("Continue watching", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, bottom = 10.dp))
                                ContinueRow(state.continueWatching, onOpen, onRemove = app::dismissContinueWatching)
                            }
                        }
                    }
                    if (hasEpisodes) {
                        item(key = "episodes", span = { GridItemSpan(maxLineSpan) }, contentType = "episodes") {
                            Column(Modifier.edgeToEdge()) { NewEpisodesRow(episodes, onOpen, onSeeAll = onNewEpisodes) }
                        }
                    }
                    if (state.items.size > 1) {
                        item(key = "all", span = { GridItemSpan(maxLineSpan) }, contentType = "label") {
                            Column(Modifier.edgeToEdge()) { LibraryFilterBar(filter, kinds, onChange = filterVm::set) }
                        }
                    }
                    if (shown.isEmpty() && state.items.isNotEmpty()) {
                        item(key = "none", span = { GridItemSpan(maxLineSpan) }, contentType = "none") {
                            Text("Nothing here.", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.padding(vertical = 12.dp))
                        }
                    }
                    items(shown, key = { it.id }, contentType = { "poster" }) { item ->
                        Box {
                            PosterTile(item.poster, item.name, item.posterShape, onClick = {
                                TitleCache.tapped(item)
                                onOpen(item.kind, item.id)
                            }, progress = item.progress.takeIf { it > 0f }, kind = item.kind)
                            NewMark(item.newEpisodes, Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
        }
    }
}

/** For a row in the grid that scrolls edge to edge: undoes the grid's side padding. */
private fun Modifier.edgeToEdge(): Modifier = layout { measurable, constraints ->
    val extra = 20.dp.roundToPx()
    val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + extra * 2, minWidth = constraints.maxWidth + extra * 2))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}
