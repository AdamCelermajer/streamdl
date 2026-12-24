package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PullableMessage
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val Breaks = Regex("\\s+")

data class BrowseState(
    val addons: List<Addon> = emptyList(),
    val loading: Boolean = true,
    /** Pulled down: the list stays while it is asked for again. */
    val refreshing: Boolean = false,
    val error: String? = null,
)

class BrowseAddonsViewModel : ViewModel() {
    private val _state = MutableStateFlow(BrowseState())
    val state: StateFlow<BrowseState> = _state

    init {
        load()
    }

    fun load(refresh: Boolean = false) {
        if (_state.value.refreshing) return
        _state.update { it.copy(loading = !refresh, refreshing = refresh, error = null) }
        viewModelScope.launch {
            try {
                val addons = CoreProvider.await().addonCollection(refresh)
                _state.value = BrowseState(addons.distinctBy { it.transportUrl }, loading = false)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(loading = false, refreshing = false, error = t.userMessage()) }
            }
        }
    }
}

/**
 * Stremio's public list of addons, to install from: the official ones, then those of the
 * community, with a search and a filter by what they provide. [provides]: the filter it opens with.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseAddonsScreen(
    app: AppViewModel,
    addons: AddonsViewModel,
    provides: Provides?,
    onBack: () -> Unit,
    vm: BrowseAddonsViewModel = viewModel { BrowseAddonsViewModel() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val installed by addons.installed.collectAsStateWithLifecycle()
    val busy by addons.busy.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(provides?.name) }
    val filter = Provides.of(filterName)
    val reconnecting = retryOnReconnect(online = online, failed = state.error != null, busy = state.loading || state.refreshing, retry = vm::load)
    val shown = remember(state.addons, query, filterName) { findAddons(state.addons, query, filter) }
    val listState = rememberLazyListState()
    // Another search or filter: from the top.
    var place by rememberSaveable { mutableStateOf("$query|$filterName") }
    LaunchedEffect(query, filterName) {
        if (place != "$query|$filterName") listState.scrollToItem(0)
        place = "$query|$filterName"
    }
    // In a low window (a phone on its side) search and filter scroll away with the list.
    val pinned = windowDp().height >= 480
    val controls = @Composable { Controls(query, { query = it }, filter, { filterName = it?.name }) }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("Addons", onBack = onBack)
        when {
            state.addons.isEmpty() && (state.loading || reconnecting) -> LoadingBox()
            state.addons.isEmpty() -> PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.load(refresh = true) }, modifier = Modifier.fillMaxSize()) {
                if (!online) PullableMessage(Icons.Rounded.CloudOff, "You are offline", actionLabel = "Try again", onAction = vm::load)
                else PullableMessage(Icons.Rounded.CloudOff, "Could not load the addons", detail = state.error, actionLabel = "Try again", onAction = vm::load)
            }
            else -> {
                if (pinned) controls()
                PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.load(refresh = true) }, modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (!pinned) item(key = "controls") { controls() }
                        // The list from before stays when asking again failed.
                        state.error?.let { item(key = "error") { Caption("Could not refresh: $it", Palette.Rose) } }
                        val (official, community) = shown.partition { it.official }
                        if (shown.isEmpty()) {
                            item(key = "none") {
                                MessageBox(
                                    Icons.Rounded.Search, "No addons found",
                                    detail = if (query.isBlank()) null else "Not listed? Paste its address in Settings.",
                                    actionLabel = "Show all", onAction = { query = ""; filterName = null }, compact = true,
                                )
                            }
                        }
                        if (official.isNotEmpty()) {
                            item(key = "official") { Heading("Official") }
                            items(official, key = { it.transportUrl }, contentType = { "addon" }) { AddonCard(it, installed, busy, addons) }
                        }
                        if (community.isNotEmpty()) {
                            item(key = "community") {
                                Heading("Community")
                            }
                            items(community, key = { it.transportUrl }, contentType = { "addon" }) { AddonCard(it, installed, busy, addons) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Controls(query: String, onQuery: (String) -> Unit, filter: Provides?, onFilter: (Provides?) -> Unit) {
    val side = if (windowDp().height >= 480) 16.dp else 0.dp
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        OutlinedTextField(
            value = query, onValueChange = onQuery,
            placeholder = { Text("Search addons") }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, contentDescription = "Clear") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth().padding(horizontal = side),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf<Provides?>(null) + Provides.entries) { choice ->
                FilterChip(
                    selected = choice == filter,
                    onClick = { onFilter(choice) },
                    label = { Text(choice?.label ?: "All") },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.Amber, selectedLabelColor = Palette.Ink),
                )
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 8.dp, start = 4.dp))
}

@Composable
private fun Caption(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 4.dp))
}

/** One addon of the list. A tap opens its sheet, with the whole description. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddonCard(addon: Addon, installed: List<Addon>, busy: Set<String>, vm: AddonsViewModel, browser: UriHandler = LocalUriHandler.current) {
    val own = remember(addon, installed) { installedAs(addon, installed) }
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Palette.Night)
            .clickable(onClickLabel = "Show the addon") { vm.show((own ?: addon).transportUrl, addon.host, own ?: addon) }
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AddonPicture(addon, 44)
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(addon.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                addon.summary()?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        // As one paragraph: here it is cut after a few lines.
        addon.description?.let {
            Text(it.replace(Breaks, " "), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val idle = addon.transportUrl !in busy && own?.transportUrl !in busy
            val page = own ?: addon
            when {
                own != null -> Tag("Installed", Palette.Mint, Modifier.padding(top = 6.dp, bottom = 8.dp))
                addon.configurationRequired -> Button(onClick = { vm.configure(addon, browser) }) { Text("Configure") }
                else -> Button(onClick = { vm.installFromList(addon) }, enabled = idle) { Text("Install") }
            }
            if (page.configureUrl != null && (own != null || !addon.configurationRequired)) TextButton(onClick = { vm.configure(page, browser) }) { Text("Configure") }
            if (own != null && !own.`protected`) TextButton(onClick = { vm.askRemove(own) }, enabled = idle) { Text("Remove", color = Palette.Rose) }
            if (!idle) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            if (addon.adult) Tag("For adults", Palette.Rose)
        }
    }
}
