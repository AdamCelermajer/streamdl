package dev.streamdl.app.ui

import dev.streamdl.app.ui.account.SignInScreen
import dev.streamdl.app.ui.account.FirstStart
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.Explore
import dev.streamdl.app.ui.icons.Home
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.rememberTextMeasurer
import dev.streamdl.app.ui.common.windowDp
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.savedstate.read
import coil3.compose.setSingletonImageLoaderFactory
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.addons.AddonHost
import dev.streamdl.app.ui.addons.AddonsViewModel
import dev.streamdl.app.ui.addons.BrowseAddonsScreen
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.pictureLoader
import dev.streamdl.app.ui.common.takesClearedFocus
import dev.streamdl.app.ui.common.uriEncode
import dev.streamdl.app.ui.detail.DetailScreen
import dev.streamdl.app.ui.discover.DiscoverScreen
import dev.streamdl.app.ui.downloads.DownloadsScreen
import dev.streamdl.app.ui.downloads.OfflineShowScreen
import dev.streamdl.app.ui.episodes.NewEpisodesScreen
import dev.streamdl.app.ui.home.HomeScreen
import dev.streamdl.app.ui.library.LibraryScreen
import dev.streamdl.app.ui.listen.belowListenBar
import dev.streamdl.app.ui.search.SearchScreen
import dev.streamdl.app.ui.settings.SettingsScreen
import dev.streamdl.app.ui.streams.TorrentQuestions
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.StreamDlTheme

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home(Routes.HOME, "Home", Icons.Rounded.Home),
    Discover(Routes.DISCOVER, "Discover", Icons.Rounded.Explore),
    Library(Routes.LIBRARY, "Library", Icons.Rounded.VideoLibrary),
    Downloads("downloads", "Downloads", Icons.Rounded.Download),
    Settings(Routes.SETTINGS, "Settings", Icons.Rounded.Settings),
}

object Routes {
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val SEARCH = "search"
    const val ADDONS = "addons?provides={provides}"
    const val DETAIL = "detail/{kind}/{id}"
    const val OFFLINE_SHOW = "offline/{metaId}"
    const val NEW_EPISODES = "episodes"
    const val SIGN_IN = "signin"
    fun detail(kind: String, id: String) = "detail/${uriEncode(kind)}/${uriEncode(id)}"
    /** [provides]: the name of a [Provides], the filter the list opens with. */
    fun addons(provides: String?) = if (provides == null) "addons" else "addons?provides=$provides"
    fun offlineShow(metaId: String) = "offline/${uriEncode(metaId)}"
}

/** The whole app: theme, image cache, adaptive navigation (bottom bar on phones, rail on wide screens). [startRoute]: the
 * tab to open on (a route of [Routes] or "library", "downloads", "settings", or a detail page
 * "detail/<kind>/<id>"); null: Home, or Downloads when offline. The iOS UI tests use it for their screenshots. */
@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun StreamDlRoot(startRoute: String? = null) {
    setSingletonImageLoaderFactory(::pictureLoader)
    StreamDlTheme {
        val app: AppViewModel = viewModel { AppViewModel() }
        val addons: AddonsViewModel = viewModel { AddonsViewModel(app::say) }
        // Offline at start: open on Downloads, the only tab that works without a network.
        // Saved: the restored back stack must keep the start destination it was built on, also
        // when the connection has changed by the time the activity is created again.
        val start = rememberSaveable { startRoute?.takeIf { !it.contains('/') } ?: if (Platform.current.isOnline()) Tab.Home.route else Tab.Downloads.route }
        val nav = rememberNavController()
        val entry by nav.currentBackStackEntryAsState()
        // A start on a detail page ("detail/movie/tt...": the iOS UI tests' screenshots) opens it over
        // Home, once the graph is there.
        LaunchedEffect(Unit) {
            if (startRoute?.startsWith("detail/") == true) {
                snapshotFlow { entry }.first { it != null }
                nav.navigate(startRoute)
            }
        }
        val route = entry?.destination?.route
        val coreError by app.coreError.collectAsStateWithLifecycle()
        // (Not the list itself: it changes twice a second, and with it all of the app.)
        val activeCount by remember(app) { app.downloads.map(::activeDownloads).distinctUntilChanged() }
            .collectAsStateWithLifecycle(activeDownloads(app.downloads.value))
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
            app.messages.collect { snackbar.showSnackbar(it) }
        }
        // The first start: the welcome page in place of the app. Nothing is shown until it is known whether it is one.
        // A link or a notification that started the app is taken up afterwards.
        val firstStart by app.firstStart.collectAsStateWithLifecycle()
        if (startRoute == null && firstStart != false) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { if (firstStart == true) FirstStart(app) }
            return@StreamDlTheme
        }
        TorrentQuestions()

        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val sizeClass = WindowSizeClass.calculateFromSize(DpSize(maxWidth, maxHeight))
            val wide = sizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            val topLevel = Tab.entries.any { it.route == route }
            // The tab a pushed page (a title, Search) was opened from: it stays marked in the
            // rail, and a tap on it goes back to it.
            var parentTab by rememberSaveable { mutableStateOf(start) }
            LaunchedEffect(route) { if (topLevel && route != null) parentTab = route }
            val tabTap: (Tab) -> Unit = { tab ->
                when {
                    route == tab.route -> app.tabReselected(tab.route)
                    !topLevel && parentTab == tab.route -> if (!nav.popBackStack(tab.route, inclusive = false)) nav.goTab(tab.route)
                    else -> nav.goTab(tab.route)
                }
            }
            // A phone on its side has little height and no width to spare: pushed pages get the
            // whole screen there, as they do in portrait (no bottom bar). Tablets keep the rail.
            val lowWindow = maxHeight < 480.dp
            val showRail = wide && (topLevel || !lowWindow)

            Row(Modifier.fillMaxSize()) {
                if (showRail) {
                    NavigationRail(containerColor = Palette.Night) {
                        Spacer(Modifier.size(8.dp))
                        Tab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = (if (topLevel) route else parentTab) == tab.route,
                                onClick = { tabTap(tab) },
                                icon = { TabIcon(tab, activeCount) },
                                label = { TabLabel(tab) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = Palette.Amber, selectedTextColor = Palette.Amber,
                                    indicatorColor = Palette.AmberDeep,
                                    unselectedIconColor = Palette.TextFaint, unselectedTextColor = Palette.TextFaint,
                                ),
                            )
                        }
                    }
                }
                Scaffold(
                    // Without the rail nothing keeps the page clear of a camera cut-out at the side.
                    modifier = Modifier.weight(1f).then(if (showRail) Modifier else Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))),
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.navigationBars,
                    snackbarHost = { SnackbarHost(snackbar) },
                    bottomBar = belowListenBar(atTheEdge = wide || !topLevel) {
                        if (!wide && topLevel) {
                            val tabTextScale = barTextScale()
                            NavigationBar(containerColor = Palette.Night, tonalElevation = 0.dp) {
                                Tab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = route == tab.route,
                                        onClick = { tabTap(tab) },
                                        icon = { TabIcon(tab, activeCount) },
                                        label = { TabLabel(tab, tabTextScale) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = Palette.Amber, selectedTextColor = Palette.Amber,
                                            indicatorColor = Palette.AmberDeep,
                                            unselectedIconColor = Palette.TextFaint, unselectedTextColor = Palette.TextFaint,
                                        ),
                                    )
                                }
                            }
                        }
                    },
                ) { padding ->
                    // Consumed: a page's imePadding() then adds only what the keyboard covers more than the bar.
                    Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).takesClearedFocus()) {
                        val error = coreError
                        if (error != null) {
                            MessageBox(Icons.Rounded.CloudOff, "The app could not start", detail = error)
                        } else {
                            // Double taps during a transition must not navigate or pop twice.
                            val open: (NavBackStackEntry) -> (String, String) -> Unit = { from ->
                                { kind, id -> if (from.isFront()) nav.navigate(Routes.detail(kind, id)) }
                            }
                            val back: (NavBackStackEntry) -> () -> Unit = { from ->
                                { if (from.isFront()) nav.popBackStack() }
                            }
                            val signIn = { nav.navigate(Routes.SIGN_IN) { launchSingleTop = true } }
                            NavHost(navController = nav, startDestination = start) {
                                composable(Tab.Home.route) {
                                    HomeScreen(
                                        app = app,
                                        onOpen = open(it),
                                        onSearch = { nav.navigate(Routes.SEARCH) { launchSingleTop = true } },
                                        onSeeAll = { query ->
                                            app.pendingDiscover.value = query
                                            nav.goTab(Tab.Discover.route)
                                        },
                                        onOpenDownloads = { nav.goTab(Tab.Downloads.route) },
                                        onSignIn = signIn,
                                    )
                                }
                                composable(Routes.SIGN_IN) {
                                    SignInScreen(app, onBack = back(it), onDone = back(it))
                                }
                                composable(Tab.Discover.route) {
                                    DiscoverScreen(app = app, onOpen = open(it), onSearch = { nav.navigate(Routes.SEARCH) { launchSingleTop = true } }, onSignIn = signIn)
                                }
                                composable(Tab.Library.route) {
                                    LibraryScreen(
                                        app = app, onOpen = open(it), onSignIn = signIn,
                                        onNewEpisodes = { nav.navigate(Routes.NEW_EPISODES) { launchSingleTop = true } },
                                    )
                                }
                                composable(Routes.NEW_EPISODES) {
                                    NewEpisodesScreen(app = app, onOpen = open(it), onBack = back(it))
                                }
                                composable(Tab.Downloads.route) { from ->
                                    DownloadsScreen(
                                        app = app,
                                        onOpenShow = { metaId -> if (from.isFront()) nav.navigate(Routes.offlineShow(metaId)) },
                                        onBrowse = { nav.goTab(Tab.Home.route) },
                                        onOpenTitle = open(from),
                                    )
                                }
                                composable(Tab.Settings.route) {
                                    SettingsScreen(app = app, addons = addons, onSignIn = signIn)
                                }
                                composable(Routes.SEARCH) {
                                    SearchScreen(onOpen = open(it), onBack = back(it))
                                }
                                composable(Routes.DETAIL) { backStack ->
                                    DetailScreen(
                                        app = app,
                                        kind = backStack.arguments?.read { getStringOrNull("kind") }.orEmpty(),
                                        id = backStack.arguments?.read { getStringOrNull("id") }.orEmpty(),
                                        onBack = back(backStack),
                                        onOpenDownloads = { nav.goTab(Tab.Downloads.route) },
                                        onOtherTitle = { kind, id -> nav.navigate(Routes.detail(kind, id)) },
                                    )
                                }
                                composable(Routes.ADDONS) { backStack ->
                                    BrowseAddonsScreen(
                                        app = app,
                                        addons = addons,
                                        provides = Provides.of(backStack.arguments?.read { getStringOrNull("provides") }),
                                        onBack = back(backStack),
                                    )
                                }
                                composable(Routes.OFFLINE_SHOW) { backStack ->
                                    OfflineShowScreen(
                                        app = app,
                                        metaId = backStack.arguments?.read { getStringOrNull("metaId") }.orEmpty(),
                                        onBack = back(backStack),
                                        onOpenTitle = open(backStack),
                                    )
                                }
                            }
                            // [platform] A download notification was tapped (see DownloadWork.EXTRA_OPEN_DOWNLOADS).
                            val openDownloads by Platform.current.openDownloadsRequest.collectAsStateWithLifecycle()
                            LaunchedEffect(openDownloads) {
                                if (openDownloads) {
                                    nav.goTab(Tab.Downloads.route)
                                    Platform.current.downloadsShown()
                                }
                            }
                            // stremio:// links, the install sheet, and "Browse addons" of any screen.
                            AddonHost(
                                app, addons,
                                // A title opens over the one that is shown: Back returns to that one.
                                open = { page -> nav.navigate(page) { launchSingleTop = !page.startsWith("detail/") } },
                                goTab = { nav.goTab(it) },
                            )
                            // The player asks for a video's list of streams (the next episode's, most
                            // often). A title's page opens it itself (DetailScreen); from anywhere
                            // else, a downloaded show for one, its page is opened first.
                            val otherStreams by PlayerLauncher.otherStreamsRequest.collectAsStateWithLifecycle()
                            LaunchedEffect(otherStreams) {
                                val wanted = otherStreams ?: return@LaunchedEffect
                                if (nav.currentDestination?.route != Routes.DETAIL) nav.navigate(Routes.detail(wanted.kind, wanted.metaId))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A tab's name under its icon. Five tabs share a phone's width: with the system's largest
 * text sizes the names would be cut mid-word, so their text grows at most 1.3 times (Material's
 * advice for navigation bars), and only as far as the longest name fits ([barTextScale]).
 */
@Composable
private fun TabLabel(tab: Tab, most: Float = TAB_TEXT_MOST) {
    TabTextScale(most) { Text(tab.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
}

private const val TAB_TEXT_MOST = 1.3f

/** How large the names in the bar at the bottom can be with every one of them whole; the same for all. */
@Composable
private fun barTextScale(): Float {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val style = MaterialTheme.typography.labelMedium
    // Between two tabs the bar keeps 8 dp free; 2 dp more, for what a phone's font rounds up.
    val room = (windowDp().width - 8 * (Tab.entries.size - 1)) / Tab.entries.size - 2
    val wanted = density.fontScale.coerceAtMost(TAB_TEXT_MOST)
    return remember(room, wanted, density, style) {
        val widest = Tab.entries.maxOf { measurer.measure(it.label, style, maxLines = 1, softWrap = false, density = Density(density.density, wanted)).size.width } / density.density
        if (widest <= room) wanted else (wanted * room / widest).coerceAtLeast(0.7f)
    }
}

/** The tab bar's text (names, download count) grows with the system text size up to [most] times. */
@Composable
private fun TabTextScale(most: Float = TAB_TEXT_MOST, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(most)), content = content)
}

@Composable
private fun TabIcon(tab: Tab, activeDownloads: Int) {
    if (tab == Tab.Downloads && activeDownloads > 0) {
        // The count sits off the icon's corner, not on the arrow.
        BadgedBox(
            badge = {
                Badge(containerColor = Palette.Cyan, contentColor = Palette.Ink, modifier = Modifier.offset(x = 6.dp, y = (-4).dp)) {
                    TabTextScale { Text(activeDownloads.toString()) }
                }
            },
        ) {
            Icon(tab.icon, contentDescription = tab.label)
        }
    } else {
        Icon(tab.icon, contentDescription = tab.label)
    }
}

private fun NavBackStackEntry.isFront(): Boolean = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

private fun NavHostController.goTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun activeDownloads(items: List<DownloadItem>): Int =
    items.count { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.PREPARING }
