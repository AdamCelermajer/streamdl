package dev.streamdl.app.ui.addons

import dev.streamdl.app.ui.desk.sideRoom
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.rightClick
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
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
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.DragOrder
import dev.streamdl.app.ui.common.DragPlace
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuButton
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.dragHandle
import dev.streamdl.app.ui.common.leftByArrows
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.rememberDragOrder
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.settings.addonAddress
import dev.streamdl.app.ui.settings.addonHost
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.Show
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal val Breaks = Regex("\\s+")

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

// An address can hold the user's keys: it is never written to the saved-state bundle.
internal val QuerySaver = Saver<String, String>(save = { if (looksLikeAddress(it)) "" else it }, restore = { it })

/**
 * The addons: the installed ones, then Stremio's public list to install from (the official ones,
 * those of the community), with a filter by what they provide. The search also takes an addon's
 * address. [provides]: the filter it opens with.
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
    var query by rememberSaveable(stateSaver = QuerySaver) { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(provides?.name) }
    val filter = Provides.of(filterName)
    val reconnecting = retryOnReconnect(online = online, failed = state.error != null, busy = state.loading || state.refreshing, retry = vm::load)
    // Installed ones are at the top. One installed just now also keeps its place in the list, where the eye is.
    val before = remember { addons.installed.value.map { it.transportUrl }.toSet() }
    val address = looksLikeAddress(query)
    val own = remember(installed, query, filterName) { if (address) emptyList() else findAddons(installed, query, filter) }
    val shown = remember(state.addons, installed, query, filterName) {
        if (address) emptyList() else findAddons(state.addons, query, filter).filter { installedAs(it, installed)?.transportUrl !in before }
    }
    val listState = rememberLazyListState()
    // Held, a row can be dragged. Not in search results: those have an order of their own.
    val mayChange by addons.mayChange.collectAsStateWithLifecycle()
    val drag = rememberDragOrder(listState, own.map { OWN + it.transportUrl }) { keys -> addons.arrange(keys.map { it.removePrefix(OWN) }) }
    val ownRows = drag.order?.let { order -> arranged(own, order) { OWN + it.transportUrl } } ?: own
    // Another search or filter: from the top.
    var place by rememberSaveable(stateSaver = QuerySaver) { mutableStateOf("$query|$filterName") }
    LaunchedEffect(query, filterName) {
        if (place != "$query|$filterName") listState.scrollToItem(0)
        place = "$query|$filterName"
    }
    // In a low window (a phone on its side) search and filter scroll away with the list.
    val pinned = windowDp().height >= 480
    val controls = @Composable { Controls(query, { query = it }, filter, { filterName = it?.name }) }

    val user by app.user.collectAsStateWithLifecycle()
    if (onTv) TvAddons(
        state, installed, busy, online, waiting = state.loading || reconnecting, signedIn = user != null, addons, query, { query = it }, filter, { filterName = it?.name }, startAtShop = provides != null, onRetry = vm::load,
    )
    else Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("Addons", Modifier.padding(horizontal = sideRoom(640.dp)), onBack = onBack)
        if (pinned) controls()
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.load(refresh = true) }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize().scrolls(listState),
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!pinned) item(key = "controls") { controls() }
                if (isAddonAddress(query)) item(key = "address") { AddressCard(query, busy, addons) { query = "" } }
                if (own.isNotEmpty()) {
                    item(key = "installed") { Heading("Installed") }
                    items(ownRows, key = { OWN + it.transportUrl }, contentType = { "own" }) { addon ->
                        DragPlace(drag, OWN + addon.transportUrl) {
                            InstalledRow(addon, busy, addons, drag.takeIf { mayChange && query.isBlank() && own.size > 1 }) { by ->
                                moved(own.map { it.transportUrl }, addon.transportUrl, by)?.let(addons::arrange) != null
                            }
                        }
                    }
                }
                if (address) return@LazyColumn
                val (official, community) = shown.partition { it.official }
                if (official.isNotEmpty()) {
                    item(key = "official") { Heading("Official") }
                    items(official, key = { it.transportUrl }, contentType = { "addon" }) { AddonCard(it, installed, busy, addons) }
                }
                if (community.isNotEmpty()) {
                    item(key = "community") { Heading("Community") }
                    items(community, key = { it.transportUrl }, contentType = { "addon" }) { AddonCard(it, installed, busy, addons) }
                }
                when {
                    state.addons.isEmpty() && (state.loading || reconnecting) -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    state.addons.isEmpty() -> item(key = "failed") {
                        MessageBox(
                            Icons.Rounded.CloudOff, if (online) "Could not load the addons" else "You are offline",
                            detail = if (online) state.error else null, actionLabel = "Try again", onAction = vm::load, compact = true,
                        )
                    }
                    // The list from before stays when asking again failed.
                    state.error != null -> item(key = "error") { Caption("Could not refresh: ${state.error}", Palette.Rose) }
                    shown.isEmpty() && own.isEmpty() && !isAddonAddress(query) -> item(key = "none") {
                        MessageBox(Icons.Rounded.Search, "No addons found", actionLabel = "Show all", onAction = { query = ""; filterName = null }, compact = true)
                    }
                }
            }
        }
    }
}

/** The address in the search field: install from there. */
@Composable
private fun AddressCard(query: String, busy: Set<String>, addons: AddonsViewModel, onInstalled: () -> Unit) {
    var problem by remember(query) { mutableStateOf<String?>(null) }
    val working = addonAddress(query) in busy
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Palette.Night).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Only the server: what follows can hold keys.
            Text(addonHost(query), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (working) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Button(onClick = { addons.installAddress(query) { why, _ -> problem = why; if (why == null) onInstalled() } }, enabled = !working) { Text("Install") }
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Rose) }
    }
}

/** The keys of the installed addons' rows: an addon can be in the public list below too. */
private const val OWN = "own:"

/**
 * One of the installed addons. A tap opens its sheet; held, it can be dragged to another place.
 * [move]: the same without a finger on the screen (screen readers), by one place; false: it is at the end.
 */
@Composable
private fun InstalledRow(
    addon: Addon, busy: Set<String>, vm: AddonsViewModel, drag: DragOrder?,
    browser: UriHandler = LocalUriHandler.current, move: (Int) -> Boolean,
) {
    val held = drag?.held == OWN + addon.transportUrl
    val menu = rememberRowMenu(
        listOfNotNull(
            if (addon.configureUrl != null) RowAction("Configure") { vm.configure(addon, browser) } else null,
            if (!addon.`protected`) RowAction("Remove") { vm.askRemove(addon) } else null,
        ),
    )
    Row(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(if (held) Palette.Slate else Palette.Night)
            .clickable(interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), onClickLabel = "Show the addon") { vm.show(addon.transportUrl, addon.host, addon) }
            .then(if (menu.hasActions && addon.transportUrl !in busy) Modifier.rightClick { menu.open(it) } else Modifier)
            .then(
                if (drag == null) Modifier
                else Modifier.dragHandle(drag, OWN + addon.transportUrl).semantics {
                    customActions = listOf(CustomAccessibilityAction("Move up") { move(-1) }, CustomAccessibilityAction("Move down") { move(1) })
                },
            )
            .heightIn(min = 60.dp).padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AddonPicture(addon, 36)
        Text(addon.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        when {
            addon.transportUrl in busy -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(15.dp).size(18.dp))
            menu.hasActions -> RowMenuButton(menu, addon.name)
        }
    }
}

@Composable
private fun Controls(query: String, onQuery: (String) -> Unit, filter: Provides?, onFilter: (Provides?) -> Unit) {
    val side = if (windowDp().height >= 480) 16.dp + sideRoom(672.dp) else 0.dp
    val focus = remember { FocusRequester() }
    OnDeskKey(DeskKeys.search) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        OutlinedTextField(
            value = query, onValueChange = onQuery,
            placeholder = { Text("Search or paste an address", maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, contentDescription = "Clear") } },
            // An address can carry the user's keys: the keyboard must not learn it.
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().padding(horizontal = side).focusRequester(focus).leftByArrows(),
        )
        SideRow(contentPadding = PaddingValues(horizontal = side), spacing = 8.dp) {
            items(listOf<Provides?>(null) + Provides.entries) { choice ->
                FilterChip(
                    selected = choice == filter,
                    onClick = { onFilter(choice) },
                    label = { Text(choice?.label ?: "All") },
                    colors = amberChip(),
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
            .clickable(interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), onClickLabel = "Show the addon") { vm.show((own ?: addon).transportUrl, addon.host, own ?: addon) }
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
            if (own != null && !own.`protected`) TextButton(onClick = { vm.askRemove(own) }, enabled = idle) { Text("Remove", color = shade(Palette.Rose)) }
            if (!idle) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            if (addon.adult) Tag("For adults", Palette.Rose)
        }
    }
}
