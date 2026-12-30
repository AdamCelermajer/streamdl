package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.settings.addonAddress
import dev.streamdl.app.ui.settings.addonHost
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import dev.streamdl.app.ui.tv.Description
import dev.streamdl.app.ui.tv.Dots
import dev.streamdl.app.ui.tv.TopFade
import dev.streamdl.app.ui.tv.TvField
import dev.streamdl.app.ui.tv.TvPick
import dev.streamdl.app.ui.tv.TvSide
import dev.streamdl.app.ui.tv.TvStrip
import dev.streamdl.app.ui.tv.inkOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Shelf(val label: String) { Installed("Installed"), Official("Official"), Community("Community") }

/** The addons at the left, and the one the remote is on at the right, with what can be done with it. */
@Composable
internal fun TvAddons(
    state: BrowseState, installed: List<Addon>, busy: Set<String>, online: Boolean, waiting: Boolean, signedIn: Boolean, vm: AddonsViewModel,
    query: String, onQuery: (String) -> Unit, filter: Provides?, onFilter: (Provides?) -> Unit, startAtShop: Boolean, onRetry: () -> Unit,
) {
    var shelf by rememberSaveable { mutableStateOf(if (startAtShop) Shelf.Official else Shelf.Installed) }
    var searching by remember { mutableStateOf(query.isNotEmpty()) }
    val address = looksLikeAddress(query)
    val shown = remember(state.addons, installed, query, filter, shelf) {
        when {
            address -> emptyList()
            query.isNotBlank() -> (findAddons(installed, query, filter) + findAddons(state.addons, query, filter).filter { installedAs(it, installed) == null }).distinctBy { it.transportUrl }
            shelf == Shelf.Installed -> findAddons(installed, "", filter)
            else -> findAddons(state.addons, "", filter).filter { it.official == (shelf == Shelf.Official) }
        }
    }
    // The one that is looked at: the remote's, once it stops there.
    var under by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(under) {
        delay(160)
        chosen = under
    }
    val addon = shown.firstOrNull { it.transportUrl == chosen } ?: shown.firstOrNull()
    val row = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    val list = rememberLazyListState()
    var inDetails by remember { mutableStateOf(false) }
    // The one that is being removed, with the remote on it.
    var leaving by remember { mutableStateOf<String?>(null) }
    // Another page asked for one kind only: that is said, and can be undone.
    val picks = remember { filter != null }
    val scope = rememberCoroutineScope()
    fun back() {
        runCatching { row.requestFocus() }
    }
    if (inDetails) MenuBackHandler { back() }
    LaunchedEffect(shelf, query, filter) { list.scrollToItem(0) }
    // The remote begins at the first addon; and it is not lost with one that was removed.
    LaunchedEffect(shown.isEmpty(), shown.none { it.transportUrl == under }) {
        if (searching || shown.isEmpty() || (under != null && shown.any { it.transportUrl == under })) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        if (under == null || inDetails || under == leaving) runCatching { row.requestFocus() }
        leaving = null
    }

    Box(Modifier.fillMaxSize()) {
        if (searching) {
            TvField(
                query, onQuery, onDone = {}, down = { runCatching { (if (address) first else row).requestFocus() }.isSuccess }, there = true, Modifier.padding(start = TvSide - 10.dp, top = 78.dp), field,
                hint = "Search or paste an address", width = 424.dp, secret = true, icon = House.search,
            )
            // Left empty, the page is as it was. (From the details back to the list first.)
            if (!inDetails) MenuBackHandler {
                onQuery("")
                searching = false
                scope.launch {
                    withFrameNanos { }
                    back()
                }
            }
        } else {
            Text("Addons", Modifier.padding(start = TvSide, top = 71.dp), style = MaterialTheme.typography.displayMedium, maxLines = 1)
            Row(Modifier.padding(top = 80.dp).width(470.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                if (picks) TvPick("Show", filter?.label ?: "All kinds", listOf<Provides?>(null) + Provides.entries, { it?.label ?: "All kinds" }, { it == filter }, onFilter)
                SearchKey { searching = true }
            }
        }
        if (query.isBlank()) TvStrip(Shelf.entries, { it.label }, { it == shelf }, { shelf = it }, Modifier.padding(start = TvSide - 12.dp, top = 136.dp))
        else if (!address) Text(if (shown.isEmpty()) "Nothing found" else if (shown.size == 1) "1 addon" else "${shown.size} addons", Modifier.padding(start = TvSide, top = 146.dp), style = poster(22, 26, 600), color = Stage.Mid)

        if (address) AddressDetails(query, busy, vm, first) {
            onQuery("")
            searching = false
            shelf = Shelf.Installed
        }
        else if (shown.isEmpty()) {
            val failed = shelf != Shelf.Installed && state.addons.isEmpty() && !waiting
            Column(Modifier.padding(start = TvSide, top = 200.dp).width(400.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                if (waiting && shelf != Shelf.Installed) Column(Modifier.pulse(rememberPulse()).loading(), verticalArrangement = Arrangement.spacedBy(4.dp)) { repeat(5) { Blank(Modifier.fillMaxWidth().height(58.dp)) } }
                else {
                    Text(if (failed) (if (online) "Could not load the addons." else "You are offline.") else if (query.isNotBlank()) "Try another word." else "None of this kind.", style = MaterialTheme.typography.bodyLarge, color = Stage.Read)
                    if (failed) Button(onRetry) { Text("Try again") }
                }
            }
        }
        FromTop(76.dp) {
            LazyColumn(Modifier.padding(start = 46.dp, top = 186.dp).width(424.dp).fillMaxHeight().focusRestorer(), list, contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(shown, key = { it.transportUrl }, contentType = { "addon" }) { item ->
                    val own = remember(item, installed) { installedAs(item, installed) }
                    AddonLine(
                        item, installed = own != null && shelf != Shelf.Installed || query.isNotBlank() && own != null, working = item.transportUrl in busy, open = inDetails && item === addon,
                        Modifier.then(if (item === addon) Modifier.focusRequester(row) else Modifier).onFocusChanged { if (it.isFocused) under = item.transportUrl }.onPreviewKeyEvent {
                            it.key == Key.DirectionRight && it.type == KeyEventType.KeyDown && item === addon && runCatching { first.requestFocus() }.isSuccess
                        },
                    ) {
                        chosen = item.transportUrl
                        under = item.transportUrl
                        scope.launch {
                            withFrameNanos { }
                            runCatching { first.requestFocus() }
                        }
                    }
                }
            }
        }
        TopFade(list, 16.dp, 186.dp, 484.dp)
        // The places of all that are installed, also while only one kind is shown.
        val places = if (shelf == Shelf.Installed && query.isBlank()) shown.map { it.transportUrl } else emptyList()
        if (addon != null && !address) Details(addon, installedAs(addon, installed), busy, signedIn, places, vm, first, Modifier.padding(start = 520.dp, top = 190.dp).width(384.dp).onFocusChanged { inDetails = it.hasFocus }, onRemove = { leaving = addon.transportUrl }, ::back)
    }
}

@Composable
private fun SearchKey(onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Box(Modifier.size(44.dp).lit(on, Stage.Rest, 22.dp).clickable(touches, null, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) { Lit(on) { Icon(House.search, "Search or paste an address", Modifier.size(22.dp)) } }
}

@Composable
private fun AddonLine(addon: Addon, installed: Boolean, working: Boolean, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.fillMaxWidth().height(58.dp).lit(on, if (open) Stage.Rest else Color.Transparent).clickable(touches, null, role = Role.Button, onClick = onClick).padding(start = 10.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            AddonTile(addon, 40.dp, 10.dp)
            Column(Modifier.weight(1f)) {
                Text(addon.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(addon.provides().joinToString(", ") { it.label }.ifEmpty { addon.host }, style = MaterialTheme.typography.bodySmall, color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (working) Icon(House.clock, "Working", Modifier.size(20.dp).pulse(rememberPulse()), tint = shade(Stage.Lamp))
            else if (installed) Icon(House.check, "Installed", Modifier.size(20.dp), tint = shade(Stage.Lamp))
        }
    }
}

/** An addon's own sign; without one its first letter, in the colours of its name. */
@Composable
internal fun AddonTile(addon: Addon, size: Dp, corner: Dp) {
    val ink = remember(addon.name) { inkOf(addon.name) }
    var there by remember(addon.logo) { mutableStateOf(false) }
    Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(Brush.linearGradient(listOf(ink.tileFrom, ink.tileTo))), contentAlignment = Alignment.Center) {
        if (!there) Text(addon.name.trim().take(1).uppercase(), style = poster(40, 40).copy(fontSize = (size.value * 0.7f).sp, lineHeight = (size.value * 0.8f).sp), color = ink.letters, maxLines = 1)
        if (!addon.logo.isNullOrBlank()) AsyncImage(imageModel(addon.logo), null, Modifier.fillMaxSize().padding(size / 10).clip(RoundedCornerShape(corner * 0.75f)), contentScale = ContentScale.Fit, onSuccess = { there = true }, onError = { there = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(addon: Addon, own: Addon?, busy: Set<String>, signedIn: Boolean, places: List<String>, vm: AddonsViewModel, first: FocusRequester, modifier: Modifier, onRemove: () -> Unit, onClose: () -> Unit) = Column(modifier) {
    val browser = LocalUriHandler.current
    val page = own ?: addon
    Row(Modifier.heightIn(min = 76.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        AddonTile(addon, 76.dp, 19.dp)
        Column {
            Text(addon.name, style = posterFor(addon.name, MaterialTheme.typography.headlineMedium), maxLines = 2, overflow = TextOverflow.Ellipsis)
            addon.summary()?.let { Text(it.replace(Dots, ", "), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Stage.Mid, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
    addon.description?.replace(Breaks, " ")?.trim()?.takeIf { it.isNotEmpty() }?.let { Description(it, 5, 384.dp, Modifier.padding(top = 22.dp)) }
    val notes = listOfNotNull("For adults.".takeIf { addon.adult }, "Not encrypted.".takeIf { addon.notEncrypted }, "Made by someone else. It can see which titles you open.".takeIf { own == null && !addon.official })
    if (notes.isNotEmpty()) Text(notes.joinToString(" "), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = Stage.Mid)
    var sure by remember(addon.transportUrl) { mutableStateOf(false) }
    val working = addon.transportUrl in busy || own?.transportUrl in busy
    // The keys change with what was done: the remote stays at the first.
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(own == null) {
        if (!here) return@LaunchedEffect
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    FlowRow(Modifier.padding(top = 24.dp).onFocusChanged { here = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val begin = Modifier.focusRequester(first)
        val sets = page.configureUrl != null
        if (own == null) {
            if (addon.configurationRequired) Button({ vm.configure(addon, browser) }, begin) { Text("Configure", maxLines = 1) }
            else Button({ if (!working) vm.installFromList(addon) }, begin) {
                Icon(if (working) House.clock else House.plus, null, Modifier.padding(end = 10.dp).size(20.dp))
                Text(if (working) "Installing" else "Install", maxLines = 1)
            }
        } else {
            if (sets) Button({ vm.configure(page, browser) }, begin) { Text("Configure", maxLines = 1) }
            if (!own.`protected`) Button(
                {
                    if (sure) {
                        onRemove()
                        onClose()
                        vm.remove(own)
                    } else sure = true
                },
                (if (sets) Modifier else begin).onFocusChanged { if (!it.isFocused) sure = false },
            ) {
                Icon(House.trash, null, Modifier.padding(end = 10.dp).size(20.dp))
                Text(if (sure) "Remove?" else "Remove", maxLines = 1)
            }
        }
        Button(onClose, if (own != null && !sets && own.`protected`) begin else Modifier) { Text("Close", maxLines = 1) }
    }
    // The addons are asked, and their rows stand, in this order. (At the end of its way a key stays, with the remote on it.)
    if (addon.transportUrl in places && places.size > 1) Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (up in listOf(true, false)) {
            val after = moved(places, addon.transportUrl, if (up) -1 else 1)
            Button({ if (after != null) vm.arrange(after) }, Modifier.alpha(if (after != null) 1f else 0.5f)) {
                Icon(House.down, null, Modifier.padding(end = 10.dp).size(20.dp).rotate(if (up) 180f else 0f))
                Text(if (up) "Move up" else "Move down", maxLines = 1)
            }
        }
    }
    if (sure) Text(if (signedIn) "Press OK again. It is removed on all your devices." else "Press OK again to remove it.", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = Stage.Mid)
}

/** The address in the field: install from there. Only the server is shown, what follows can hold keys. */
@Composable
private fun AddressDetails(query: String, busy: Set<String>, vm: AddonsViewModel, first: FocusRequester, onInstalled: () -> Unit) {
    var problem by remember(query) { mutableStateOf<String?>(null) }
    val working = addonAddress(query) in busy
    val whole = isAddonAddress(query)
    Column(Modifier.padding(start = TvSide, top = 160.dp).width(410.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(addonHost(query).ifEmpty { "An address" }, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(problem ?: if (whole) "Install the addon from this address?" else "This address is not complete.", style = MaterialTheme.typography.bodyLarge, color = Stage.Read)
        if (whole) Button({ if (!working) vm.installAddress(query) { why, installed -> problem = why; if (installed) onInstalled() } }, Modifier.focusRequester(first)) {
            Icon(if (working) House.clock else House.plus, null, Modifier.padding(end = 10.dp).size(20.dp))
            Text(if (working) "Installing" else "Install", maxLines = 1)
        }
    }
}
