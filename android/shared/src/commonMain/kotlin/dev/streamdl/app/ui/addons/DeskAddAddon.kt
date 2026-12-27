package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.retryOnReconnect
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.hasFocusFirst
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.settings.PageHead
import dev.streamdl.app.ui.settings.Pick
import dev.streamdl.app.ui.settings.addonAddress
import dev.streamdl.app.ui.settings.addonHost
import dev.streamdl.app.ui.theme.Palette

/** Addons to install, on a computer: Stremio's public list, or an address that is pasted into the search. [provides]: the filter it opens with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeskAddAddon(app: AppViewModel, vm: AddonsViewModel, provides: Provides?, list: BrowseAddonsViewModel = viewModel { BrowseAddonsViewModel() }) {
    val state by list.state.collectAsStateWithLifecycle()
    val installed by vm.installed.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    var query by rememberSaveable(stateSaver = QuerySaver) { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(provides?.name) }
    val reconnecting = retryOnReconnect(online = online, failed = state.error != null, busy = state.loading || state.refreshing, retry = list::load)
    val (official, community) = remember(state.addons, query, filterName) {
        (if (looksLikeAddress(query)) emptyList() else findAddons(state.addons, query, Provides.of(filterName))).partition { it.official }
    }
    val address = isAddonAddress(query)
    var problem by remember(query) { mutableStateOf<String?>(null) }
    val install = { if (address) vm.installAddress(query) { problem = it; if (it == null) query = "" } }

    val grid = rememberLazyGridState()
    // Another search or filter: from the top.
    var place by rememberSaveable(stateSaver = QuerySaver) { mutableStateOf("$query|$filterName") }
    LaunchedEffect(query, filterName) {
        if (place != "$query|$filterName") grid.scrollToItem(0)
        place = "$query|$filterName"
    }
    Column(Modifier.fillMaxSize()) {
        PageHead("Add addon")
        FlowRow(
            Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 14.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Find(query, { query = it }, onEnter = install, Modifier.widthIn(max = 320.dp).fillMaxWidth())
            FlowRow(Modifier.selectableGroup()) {
                (listOf<Provides?>(null) + Provides.entries).forEach { choice -> Pick(choice?.label ?: "All", on = choice?.name == filterName) { filterName = choice?.name } }
            }
        }
        RefreshBox(isRefreshing = state.refreshing, onRefresh = { list.load(refresh = true) }, modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                GridCells.Adaptive(480.dp), Modifier.fillMaxSize().scrolls(grid), state = grid,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (address) wide("address") { Address(query, working = addonAddress(query) in busy, problem, install) }
                if (looksLikeAddress(query)) return@LazyVerticalGrid
                val part = { name: String, addons: List<Addon> ->
                    if (addons.isNotEmpty()) {
                        wide(name) { Text(name, style = DeskText.Head, color = Palette.Text, modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 6.dp).semantics { heading() }) }
                        items(addons, key = { it.transportUrl }, contentType = { "addon" }) { addon ->
                            val own = remember(addon, installed) { installedAs(addon, installed) }
                            ListedAddon(addon, own, working = addon.transportUrl in busy || own?.transportUrl in busy, vm)
                        }
                    }
                }
                part("Official", official)
                part("Community", community)
                when {
                    state.addons.isEmpty() && (state.loading || reconnecting) -> wide("loading") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    state.addons.isEmpty() -> wide("failed") {
                        MessageBox(
                            Icons.Rounded.CloudOff, if (online) "Could not load the addons" else "You are offline",
                            detail = if (online) state.error else null, actionLabel = "Try again", onAction = list::load, compact = true,
                        )
                    }
                    // The list from before stays when asking again failed.
                    state.error != null -> wide("error") { Text("Could not refresh: ${state.error}", style = DeskText.Under, color = Palette.Rose, modifier = Modifier.padding(10.dp)) }
                    official.isEmpty() && community.isEmpty() && !address -> wide("none") {
                        MessageBox(Icons.Rounded.Search, "No addons found", actionLabel = "Show all", onAction = { query = ""; filterName = null }, compact = true)
                    }
                }
            }
        }
    }
}

/** As wide as the page. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

/** Words to look for, or an address: then Enter installs from there. */
@Composable
private fun Find(text: String, onText: (String) -> Unit, onEnter: () -> Unit, modifier: Modifier) {
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    val field = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val hint = "Search or paste an address"
    BasicTextField(
        text, onText, singleLine = true, textStyle = DeskText.Body.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Amber),
        // An address can carry the user's keys: nothing must learn it.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onSearch = { onEnter() }),
        modifier = modifier.height(36.dp).hasFocusFirst().focusRequester(field).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = hint }.onPreviewKeyEvent { event ->
            when {
                event.type != KeyEventType.KeyDown -> false
                event.key == Key.Escape && text.isNotEmpty() -> { onText(""); true }
                event.key == Key.DirectionDown -> { input.requestInputMode(InputMode.Keyboard); focus.moveFocus(FocusDirection.Down) }
                else -> false
            }
        },
        decorationBox = { inner ->
            val shape = RoundedCornerShape(8.dp)
            Row(
                Modifier.clip(shape).background(Palette.Slate).border(if (focused) 2.dp else 1.dp, if (focused) Palette.Amber else Palette.Line, shape).padding(start = 12.dp, end = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text(hint, style = DeskText.Body, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                if (text.isNotEmpty()) SquareButton(Icons.Rounded.Close, "Clear", size = 30.dp, iconSize = 16.dp, tint = Palette.TextDim) {
                    onText("")
                    field.requestFocus()
                }
            }
        },
    )
}

/** The address in the search: install from there. */
@Composable
private fun Address(query: String, working: Boolean, problem: String?, onInstall: () -> Unit) = Column(
    Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Only the server: what follows can hold keys.
        Text(addonHost(query), style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        DeskButton("Install", main = true, busy = working, onClick = onInstall)
    }
    problem?.let { Text(it, style = DeskText.Under, color = Palette.Rose) }
}

/** One addon of the public list; [own]: the installed one it stands for. A click shows it, with its whole description. */
@Composable
private fun ListedAddon(addon: Addon, own: Addon?, working: Boolean, vm: AddonsViewModel) {
    val browser = LocalUriHandler.current
    val page = own ?: addon
    val actions = remember(page) {
        listOfNotNull(
            if (page.configureUrl != null) RowAction("Configure") { vm.configure(page, browser) } else null,
            if (own != null && !own.`protected`) RowAction("Remove", danger = true) { vm.askRemove(own) } else null,
        )
    }
    val menu = rememberRowMenu(actions)
    Row(
        Modifier.fillMaxWidth()
            .onKeyEvent { event ->
                val asked = event.type == KeyEventType.KeyDown && (event.key == Key.Menu || (event.isShiftPressed && event.key == Key.F10))
                if (asked && menu.hasActions && !working) menu.open()
                asked
            }
            .press(8.dp, label = "Show the addon") { vm.show(page.transportUrl, addon.host, page) }
            .then(if (menu.hasActions && !working) Modifier.rightClick { menu.open(it) } else Modifier)
            .heightIn(min = 60.dp).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box {
            AddonPicture(addon, 40)
            RowMenuPopup(menu)
        }
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(addon.name, style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (addon.adult) Tag("For adults", Palette.Rose)
            }
            AddonFacts(addon)
            // As one paragraph: here it is cut after two lines.
            addon.description?.let {
                Text(it.replace(Breaks, " "), style = DeskText.Under, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
        when {
            own != null -> Row(Modifier.height(32.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = Palette.Mint, modifier = Modifier.size(16.dp))
                Text("Installed", style = DeskText.Under, color = Palette.Mint, maxLines = 1)
            }
            addon.configurationRequired -> DeskButton("Configure", Modifier.height(32.dp)) { vm.configure(addon, browser) }
            else -> DeskButton("Install", Modifier.height(32.dp), busy = working) { vm.installFromList(addon) }
        }
    }
}
