package dev.streamdl.app.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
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
import dev.streamdl.app.ui.account.AccountCorner
import dev.streamdl.app.ui.account.AppPicture
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.goTab
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.listen.belowListenBar
import dev.streamdl.app.ui.search.FirstFound
import dev.streamdl.app.ui.search.RecentSearchesViewModel
import dev.streamdl.app.ui.search.SearchViewModel
import dev.streamdl.app.ui.search.TheField
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Around every page on a computer: the places at the side, and at the top the way back, the search,
// the full screen and the account. A page of a title is under both, with its picture.

/** The places in the bar at the side. */
internal enum class Place(val route: String, val label: String, val icon: ImageVector, val chosen: ImageVector) {
    Home(Routes.HOME, "Home", Ph.Home, Ph.HomeOn),
    Discover(Routes.DISCOVER, "Discover", Ph.Discover, Ph.DiscoverOn),
    Library(Routes.LIBRARY, "Library", Ph.Library, Ph.LibraryOn),
    Downloads(Routes.DOWNLOADS, "Downloads", Ph.Download, Ph.DownloadOn),
    Addons(Routes.ADDONS, "Addons", Ph.Addons, Ph.AddonsOn),
    Settings(Routes.SETTINGS, "Settings", Ph.Settings, Ph.SettingsOn),
}

/** What the bars leave of the window for a page. */
internal fun besideBars(route: String): PaddingValues = when (route) {
    // Its picture is behind the bars.
    Routes.DETAIL -> PaddingValues()
    // Their picture goes up to the window's edge.
    Routes.HOME, Routes.DISCOVER -> PaddingValues(start = SideWidth)
    // There are none.
    Routes.SIGN_IN, Routes.WHO -> PaddingValues()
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
            else -> {
                // (It can come back with the page that was opened from it.)
                from = place.route
                nav.goTab(if (place == Place.Addons) Routes.addons(null) else place.route)
                // (It comes back with the page of those to add on it.)
                if (place == Place.Addons) nav.popBackStack(place.route, inclusive = false)
            }
        }
    }
    val menu = remember { PageMenu() }
    val ground = remember { Ground() }
    ground.Follow()
    // (A page with a film sets it when its picture is there.)
    LaunchedEffect(route) { if (route != Routes.DETAIL && route != Routes.HOME && route != Routes.DISCOVER) ground.plain() }
    CompositionLocalProvider(LocalGround provides ground, LocalTextStyle provides DeskText.Body, LocalContentColor provides Palette.Text, LocalPageMenu provides menu) {
        // (Signing in, and the PIN of a profile, have a page without anything around it.)
        val bars = route != Routes.SIGN_IN && route != Routes.WHO
        Box(Modifier.fillMaxSize().onGround().arrowKeysMoveFocus()) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    pages()
                    if (bars) TopBar(
                        app, onBack = if (nav.previousBackStackEntry != null) ({ nav.popBackStack() }) else null,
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
            if (bars) SideBar(app, if (top && route != null) route else from, onPlace = goTo)
            PageMenuPopup(menu)
        }
    }
}

/** [place]: the route of the one that is marked. What is behind it goes on under it. */
@Composable
internal fun SideBar(app: AppViewModel, place: String, onPlace: (Place) -> Unit) {
    OnDeskKey(DeskKeys.place) { number -> Place.entries.getOrNull(number)?.let(onPlace) }
    Column(
        Modifier.width(SideWidth).fillMaxHeight().padding(top = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppPicture("mark", Modifier.padding(bottom = 20.dp).size(38.dp).clip(RoundedCornerShape(9.dp)))
        Place.entries.forEach { SideButton(app, it, on = it.route == place) { onPlace(it) } }
    }
}

@Composable
private fun SideButton(app: AppViewModel, place: Place, on: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    val running = if (place == Place.Downloads) downloading(app) else null
    val tint = if (on || over) Palette.Text else Palette.Text.copy(alpha = 0.55f)
    Box(
        Modifier.size(60.dp).press(10.dp, source = source, role = Role.Tab, onClick = onClick)
            .semantics { selected = on }.then(if (running == null) Modifier else Modifier.partBelow(running)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (on) place.chosen else place.icon, contentDescription = place.label, tint = tint, modifier = Modifier.size(30.dp))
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

/** How far the downloads are: a short line under the arrow. */
private fun Modifier.partBelow(part: State<Int?>): Modifier = drawBehind {
    val line = 3.dp.toPx()
    val round = CornerRadius(line / 2)
    val at = Offset(16.dp.toPx(), size.height - 7.dp.toPx() - line)
    val whole = Size(size.width - 2 * at.x, line)
    drawRoundRect(Palette.Text.copy(alpha = 0.2f), at, whole, round)
    drawRoundRect(Palette.Text, at, whole.copy(width = whole.width * (part.value ?: 0) / 100f), round)
}

/** The bar at the top. It has no colour of its own: what is under it goes up to the window's edge. [onBack] null: there is no page before this one. */
@Composable
internal fun TopBar(app: AppViewModel, onBack: (() -> Unit)?, onSignIn: () -> Unit, modifier: Modifier = Modifier, search: @Composable (Modifier) -> Unit) {
    val desk = LocalDesk.current ?: return
    val narrow = windowDp().width <= 1000
    Row(
        modifier.fillMaxWidth().height(TopHeight).padding(start = PageSide - 9.dp, end = PageSide),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(if (narrow) Modifier else Modifier.weight(1f)) {
            SquareButton(Ph.Back, "Back", enabled = onBack != null) { onBack?.invoke() }
        }
        if (narrow) Box(Modifier.weight(1f)) { search(Modifier.widthIn(max = 320.dp).fillMaxWidth()) } else search(Modifier.width(400.dp))
        Row(if (narrow) Modifier else Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            val full = desk.isFullScreen
            SquareButton(if (full) Ph.FullScreenExit else Ph.FullScreen, if (full) "Leave the full screen" else "Full screen") { desk.toggleFullScreen() }
            AccountCorner(app, onSignIn)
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
    BoxWithConstraints(modifier.heightIn(max = 42.dp)) {
        BasicTextField(
            text, type, singleLine = true, textStyle = DeskText.Body.copy(color = Palette.Text), cursorBrush = SolidColor(Palette.Amber),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { (lately.getOrNull(picked) ?: text).takeIf { it.isNotBlank() }?.let(look) }),
            modifier = Modifier.fillMaxWidth().height(42.dp).focusRequester(field).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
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
                    Modifier.clip(RoundedCornerShape(21.dp)).background(Color(if (focused) 0x33F3F2EF else 0x1CF3F2EF)).padding(start = 18.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ph.Search, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
                    Box(Modifier.weight(1f)) {
                        if (text.isEmpty()) Text("Search", style = DeskText.Body, color = Palette.TextDim)
                        inner()
                    }
                    if (here && state.loading) SmallWait()
                    if (text.isNotEmpty()) SquareButton(Ph.Close, "Clear", size = 34.dp, iconSize = 18.dp, tint = Palette.TextDim) {
                        type("")
                        field.requestFocus()
                    }
                }
            },
        )
        val wide = maxWidth
        if (lately.isNotEmpty()) Popup(
            offset = IntOffset(0, with(LocalDensity.current) { 48.dp.roundToPx() }), onDismissRequest = { focus.clearFocus() },
        ) {
            Column(
                Modifier.width(wide).shadow(12.dp, RoundedCornerShape(12.dp)).background(Palette.Slate).padding(5.dp)
                    // The field keeps the focus, and with it this list.
                    .focusProperties { canFocus = false },
            ) {
                lately.forEachIndexed { index, search ->
                    Row(
                        Modifier.fillMaxWidth().height(42.dp).press(7.dp) { look(search) }.background(if (index == picked) Palette.SlateHigh else Color.Transparent).padding(start = 10.dp, end = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Ph.Clock, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(20.dp))
                        Text(search, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        SquareButton(Ph.Close, "Remove $search", size = 34.dp, iconSize = 17.dp, tint = Palette.TextFaint) { recent.forget(search) }
                    }
                }
            }
        }
    }
}
