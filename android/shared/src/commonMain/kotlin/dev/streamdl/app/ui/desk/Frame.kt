package dev.streamdl.app.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.account.AppPicture
import dev.streamdl.app.ui.account.Avatar
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.goTab
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.Explore
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.FullScreen
import dev.streamdl.app.ui.icons.FullScreenExit
import dev.streamdl.app.ui.icons.Home
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.List
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.VideoLibrary
import dev.streamdl.app.ui.listen.belowListenBar
import dev.streamdl.app.ui.search.FirstFound
import dev.streamdl.app.ui.search.RecentSearchesViewModel
import dev.streamdl.app.ui.search.SearchViewModel
import dev.streamdl.app.ui.search.TheField
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map




// Around every page on a computer: the places at the side, and at the top the way back, the search,
// the full screen and the account. A page of a title is under both, with its picture.

/** The places in the bar at the side. */
internal enum class Place(val route: String, val label: String, val icon: ImageVector) {
    Home(Routes.HOME, "Home", Icons.Rounded.Home),
    Discover(Routes.DISCOVER, "Discover", Icons.Rounded.Explore),
    Library(Routes.LIBRARY, "Library", Icons.Rounded.VideoLibrary),
    Downloads(Routes.DOWNLOADS, "Downloads", Icons.Rounded.Download),
    Addons(Routes.ADDONS, "Addons", Icons.Rounded.Extension),
    Settings(Routes.SETTINGS, "Settings", Icons.Rounded.Settings),
}

/** What the bars leave of the window for a page. */
internal fun besideBars(route: String): PaddingValues = when (route) {
    // Its picture is behind the bars.
    Routes.DETAIL -> PaddingValues()
    // Its picture goes up to the window's edge.
    Routes.HOME -> PaddingValues(start = SideWidth)
    // There are none.
    Routes.SIGN_IN -> PaddingValues()
    else -> PaddingValues(start = SideWidth, top = TopHeight)
}

/** The bars around the [pages] of [nav]. */
@Composable
internal fun DeskFrame(
    app: AppViewModel, nav: NavHostController, start: String, messages: SnackbarHostState, search: SearchViewModel, recent: RecentSearchesViewModel, pages: @Composable () -> Unit,
) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val top = Place.entries.any { it.route == route }
    // The place a pushed page (a title, the search) was opened from: it stays marked, and a click on it goes back to it.
    var from by rememberSaveable { mutableStateOf(start) }
    LaunchedEffect(route) { if (top && route != null) from = route }
    val goTo: (Place) -> Unit = { place ->
        when {
            route == place.route -> app.tabReselected(place.route)
            !top && from == place.route && nav.popBackStack(place.route, inclusive = false) -> Unit
            else -> nav.goTab(if (place == Place.Addons) Routes.addons(null) else place.route)
        }
    }
    CompositionLocalProvider(LocalTextStyle provides DeskText.Body, LocalContentColor provides Palette.Text) {
        // (Signing in has a page without anything around it.)
        val bars = route != Routes.SIGN_IN
        Box(Modifier.fillMaxSize().background(Palette.Ink).arrowKeysMoveFocus()) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    pages()
                    if (bars) TopBar(
                        app, onBack = if (nav.previousBackStackEntry != null) ({ nav.popBackStack() }) else null,
                        onAccount = { if (route != Routes.SETTINGS) nav.goTab(Routes.SETTINGS) },
                        onSignIn = { nav.navigate(Routes.SIGN_IN) { launchSingleTop = true } },
                        modifier = Modifier.padding(start = SideWidth),
                    ) { room ->
                        SearchField(search, recent, here = route == Routes.SEARCH, onShow = {
                            if (!nav.popBackStack(Routes.SEARCH, inclusive = false)) nav.navigate(Routes.SEARCH) { launchSingleTop = true }
                        }, room)
                    }
                    SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
                }
                Box(Modifier.padding(start = if (bars) SideWidth else 0.dp)) { belowListenBar(atTheEdge = true) { }() }
            }
            if (bars) SideBar(app, if (top && route != null) route else from, clear = route == Routes.DETAIL, onPlace = goTo)
        }
    }
}

/** [place]: the route of the one that is marked. [clear]: there is a picture behind the bar. */
@Composable
internal fun SideBar(app: AppViewModel, place: String, clear: Boolean, onPlace: (Place) -> Unit) {
    OnDeskKey(DeskKeys.place) { number -> Place.entries.getOrNull(number)?.let(onPlace) }
    Column(
        Modifier.width(SideWidth).fillMaxHeight().background(if (clear) Color.Transparent else Palette.Night).padding(top = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppPicture("mark", Modifier.padding(bottom = 12.dp).size(40.dp).clip(RoundedCornerShape(9.dp)))
        Place.entries.forEach { SideButton(app, it, on = it.route == place) { onPlace(it) } }
    }
}

@Composable
private fun SideButton(app: AppViewModel, place: Place, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    val running = if (place == Place.Downloads) downloading(app) else null
    val tint = if (on) Palette.Amber else if (over || running != null) Palette.Text else Palette.TextFaint
    Box(
        Modifier.size(58.dp).press(12.dp, source = source, role = Role.Tab, onClick = onClick).background(if (on) Color(0x12F5F1EB) else Color.Transparent)
            .semantics { selected = on }.then(if (running == null) Modifier else Modifier.ring(running)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(place.icon, contentDescription = place.label, tint = tint, modifier = Modifier.size(if (running != null) 25.dp else 29.dp))
        Hint(place.label, source, right = true)
    }
}

/** How far the downloads that are running are together, in percent. Null: there are none. (The list changes twice a second.) */
@Composable
private fun downloading(app: AppViewModel): State<Int?>? {
    val part = remember(app) { app.downloads.map(::partOf).distinctUntilChanged() }.collectAsStateWithLifecycle(partOf(app.downloads.value))
    val any by remember { derivedStateOf { part.value != null } }
    return part.takeIf { any }
}

internal fun partOf(items: List<DownloadItem>): Int? {
    val running = items.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.PREPARING }
    if (running.isEmpty()) return null
    // (One of a size that is not known yet is left out.)
    val sized = running.filter { (it.totalBytes ?: 0) > 0 }
    val all = sized.sumOf { it.totalBytes ?: 0 }
    return if (all <= 0) 0 else (sized.sumOf { it.downloadedBytes } * 100 / all).toInt().coerceIn(0, 100)
}

private fun Modifier.ring(part: State<Int?>): Modifier = drawBehind {
    val line = 3.dp.toPx()
    val edge = line * 1.5f
    val at = Offset(edge, edge)
    val whole = Size(size.width - 2 * edge, size.height - 2 * edge)
    drawArc(Color(0x26F5F1EB), 0f, 360f, useCenter = false, topLeft = at, size = whole, style = Stroke(line))
    drawArc(Palette.Amber, -90f, 3.6f * (part.value ?: 0), useCenter = false, topLeft = at, size = whole, style = Stroke(line))
}

/** The bar at the top. It has no colour of its own: what is under it goes up to the window's edge. [onBack] null: there is no page before this one. */
@Composable
internal fun TopBar(app: AppViewModel, onBack: (() -> Unit)?, onAccount: () -> Unit, onSignIn: () -> Unit, modifier: Modifier = Modifier, search: @Composable (Modifier) -> Unit) {
    val desk = LocalDesk.current ?: return
    val narrow = windowDp().width <= 1000
    Row(
        modifier.fillMaxWidth().height(TopHeight).padding(start = 14.dp, end = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(if (narrow) Modifier else Modifier.weight(1f)) {
            SquareButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", enabled = onBack != null) { onBack?.invoke() }
        }
        search(if (narrow) Modifier.weight(1f, fill = false).widthIn(max = 320.dp).fillMaxWidth() else Modifier.width(400.dp))
        Row(if (narrow) Modifier else Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            val full = desk.isFullScreen
            SquareButton(if (full) Icons.Rounded.FullScreenExit else Icons.Rounded.FullScreen, if (full) "Leave the full screen" else "Full screen") { desk.toggleFullScreen() }
            Account(app, onAccount, onSignIn)
        }
    }
}

@Composable
private fun Account(app: AppViewModel, onAccount: () -> Unit, onSignIn: () -> Unit) {
    val user by app.user.collectAsStateWithLifecycle()
    val known by app.userKnown.collectAsStateWithLifecycle()
    val current = user
    when {
        !known -> Spacer(Modifier.size(30.dp))
        current == null -> DeskButton("Sign in", Modifier.height(32.dp), onClick = onSignIn)
        else -> {
            val source = remember { MutableInteractionSource() }
            Box(Modifier.press(15.dp, source = source, onClick = onAccount).semantics { contentDescription = "Signed in as ${current.email}" }) {
                Avatar(current, 30.dp, back = Palette.AmberDeep, letter = Palette.Amber)
                Hint(current.email, source)
            }
        }
    }
}

/**
 * The search in the bar at the top: what is typed is looked for at once, on a page of its own
 * ([onShow]). Before that, what was searched for lately is under it. [here]: that page is in front.
 */
@Composable
internal fun SearchField(vm: SearchViewModel, recent: RecentSearchesViewModel, here: Boolean, onShow: () -> Unit, modifier: Modifier = Modifier) {
    // The field's own: what is typed must not wait for the page to come.
    var text by remember { mutableStateOf("") }
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(here, state.query) { text = if (here) vm.state.value.query else "" }
    var focused by remember { mutableStateOf(false) }
    val field = TheField
    val focus = LocalFocusManager.current
    OnDeskKey(DeskKeys.search) { field.requestFocus() }
    val type: (String) -> Unit = {
        text = it
        vm.setQuery(it)
        if (!here && it.isNotEmpty()) onShow()
    }
    val searches by recent.searches.collectAsStateWithLifecycle()
    val lately = if (focused && !here && text.isEmpty()) searches.take(8) else emptyList()
    var picked by remember(lately) { mutableIntStateOf(-1) }
    val look: (String) -> Unit = {
        recent.remember(it)
        type(it)
        vm.searchNow()
    }
    BoxWithConstraints(modifier.heightIn(max = 34.dp)) {
        BasicTextField(
            text, type, singleLine = true, textStyle = DeskText.Body.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Amber),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { (lately.getOrNull(picked) ?: text).takeIf { it.isNotBlank() }?.let(look) }),
            modifier = Modifier.fillMaxWidth().height(34.dp).focusRequester(field).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.key == Key.Escape && !here -> focus.clearFocus()
                    event.key == Key.DirectionDown && lately.isNotEmpty() -> picked = (picked + 1) % lately.size
                    event.key == Key.DirectionUp && lately.isNotEmpty() -> picked = (if (picked <= 0) lately.size else picked) - 1
                    event.key == Key.DirectionDown && here -> when {
                        state.rows.isNotEmpty() || text.isEmpty() && searches.isNotEmpty() -> FirstFound.requestFocus(FocusDirection.Down)
                        state.error != null -> focus.moveFocus(FocusDirection.Down)
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
            decorationBox = { inner ->
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(Palette.Slate.copy(alpha = 0.85f))
                        .border(if (focused) 2.dp else 1.dp, if (focused) Palette.Amber else Color(0x22F5F1EB), RoundedCornerShape(8.dp)).padding(start = 12.dp, end = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(18.dp))
                    Box(Modifier.weight(1f)) {
                        if (text.isEmpty()) Text("Search", style = DeskText.Body, color = Palette.TextDim)
                        inner()
                    }
                    if (here && state.loading) SmallWait()
                    if (text.isNotEmpty()) SquareButton(Icons.Rounded.Close, "Clear", size = 30.dp, iconSize = 16.dp, tint = Palette.TextDim) {
                        type("")
                        field.requestFocus()
                    }
                }
            },
        )
        val wide = maxWidth
        if (lately.isNotEmpty()) Popup(
            offset = IntOffset(0, with(LocalDensity.current) { 40.dp.roundToPx() }), onDismissRequest = { focus.clearFocus() },
        ) {
            Column(
                Modifier.width(wide).shadow(12.dp, RoundedCornerShape(10.dp)).background(Palette.Slate).border(1.dp, Palette.Line, RoundedCornerShape(10.dp)).padding(5.dp)
                    // The field keeps the focus, and with it this list.
                    .focusProperties { canFocus = false },
            ) {
                lately.forEachIndexed { index, search ->
                    Row(
                        Modifier.fillMaxWidth().height(34.dp).press(6.dp) { look(search) }.background(if (index == picked) Palette.SlateHigh else Color.Transparent).padding(start = 10.dp, end = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(16.dp))
                        Text(search, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        SquareButton(Icons.Rounded.Close, "Remove $search", size = 28.dp, iconSize = 15.dp, tint = Palette.TextFaint) { recent.forget(search) }
                    }
                }
            }
        }
    }
}
