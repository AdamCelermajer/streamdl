package dev.streamdl.app.ui

import dev.streamdl.app.ui.downloads.CancelQuestion
import dev.streamdl.app.ui.account.ProfileSheet
import dev.streamdl.app.ui.account.WhoPage
import androidx.compose.ui.Alignment
import dev.streamdl.app.ui.desk.DeskFrame
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.arrowKeysMoveFocus
import dev.streamdl.app.ui.desk.besideBars
import dev.streamdl.app.ui.desk.onGround
import dev.streamdl.app.ui.search.RecentSearchesViewModel
import dev.streamdl.app.ui.search.SearchViewModel
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.DefaultNavTransitions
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
import dev.streamdl.app.ui.account.AccountSheet
import dev.streamdl.app.ui.account.FirstStart
import dev.streamdl.app.ui.account.SignInScreen
import dev.streamdl.app.ui.addons.AddonHost
import dev.streamdl.app.ui.addons.AddonsViewModel
import dev.streamdl.app.ui.addons.BrowseAddonsScreen
import dev.streamdl.app.ui.addons.DeskAddAddon
import dev.streamdl.app.ui.addons.DeskAddons
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.BAR_TEXT_MOST
import dev.streamdl.app.ui.common.LocalConnections
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.TextScale
import dev.streamdl.app.ui.common.fittingTextScale
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.pictureLoader
import dev.streamdl.app.ui.common.takesClearedFocus
import dev.streamdl.app.ui.common.uriEncode
import dev.streamdl.app.ui.detail.DetailScreen
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.discover.ChosenList
import dev.streamdl.app.ui.discover.DiscoverScreen
import dev.streamdl.app.ui.discover.DiscoverViewModel
import dev.streamdl.app.ui.downloads.DownloadsScreen
import dev.streamdl.app.ui.downloads.OfflineShowScreen
import dev.streamdl.app.ui.episodes.NewEpisodesScreen
import dev.streamdl.app.ui.home.HomeScreen
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.Explore
import dev.streamdl.app.ui.icons.Home
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.VideoLibrary
import dev.streamdl.app.ui.library.LibraryScreen
import dev.streamdl.app.ui.listen.belowListenBar
import dev.streamdl.app.ui.search.SearchScreen
import dev.streamdl.app.ui.settings.DeskSettings
import dev.streamdl.app.ui.settings.SettingsScreen
import dev.streamdl.app.ui.streams.TorrentQuestions
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.StreamDlTheme
import dev.streamdl.app.ui.tv.BarPlace
import dev.streamdl.app.ui.tv.LocalInFront
import dev.streamdl.app.ui.tv.Plan
import dev.streamdl.app.ui.tv.Scene
import dev.streamdl.app.ui.tv.SceneLayer
import dev.streamdl.app.ui.tv.Show
import dev.streamdl.app.ui.tv.Start
import dev.streamdl.app.ui.tv.StartScene
import dev.streamdl.app.ui.tv.TvBar
import dev.streamdl.app.ui.tv.TvLive
import dev.streamdl.app.ui.tv.TvNote
import dev.streamdl.app.ui.tv.Watching
import dev.streamdl.app.ui.tv.givesWay
import dev.streamdl.app.ui.tv.isTelevision
import dev.streamdl.app.ui.tv.resting
import dev.streamdl.app.ui.tv.watched
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home(Routes.HOME, "Home", Icons.Rounded.Home),
    Discover(Routes.DISCOVER, "Discover", Icons.Rounded.Explore),
    Library(Routes.LIBRARY, "Library", Icons.Rounded.VideoLibrary),
    Downloads(Routes.DOWNLOADS, "Downloads", Icons.Rounded.Download),
    Settings(Routes.SETTINGS, "Settings", Icons.Rounded.Settings),
}

object Routes {
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val LIBRARY = "library"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val SEARCH = "search"
    /** The channels, on a television. */
    const val LIVE = "live"
    const val ADDONS = "addons?provides={provides}"
    const val ADD_ADDON = "addons/add?provides={provides}"
    const val DETAIL = "detail/{kind}/{id}"
    const val OFFLINE_SHOW = "offline/{metaId}"
    const val NEW_EPISODES = "episodes"
    const val SIGN_IN = "signin"
    const val WHO = "who/{id}"
    fun detail(kind: String, id: String) = "detail/${uriEncode(kind)}/${uriEncode(id)}"
    /** The PIN of the profile [id]. */
    fun who(id: String) = "who/${uriEncode(id)}"
    /** [provides]: the name of a [Provides], the filter the list opens with. */
    fun addons(provides: String?) = if (provides == null) "addons" else "addons?provides=$provides"
    fun addAddon(provides: String?) = if (provides == null) "addons/add" else "addons/add?provides=$provides"
    fun offlineShow(metaId: String) = "offline/${uriEncode(metaId)}"
}

/** What was watched on another device shows up here without a restart: when the user comes back, and also while the app only stands there. */
@Composable
private fun KeepUp(app: AppViewModel) {
    LifecycleResumeEffect(app) {
        app.catchUp()
        onPauseOrDispose { }
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(app, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(CATCH_UP_EVERY)
                app.catchUp()
            }
        }
    }
}

private val CATCH_UP_EVERY = 3.minutes

/** After so long Home has what it asked for at the start. */
private const val WARMS_PLAYER_MS = 3_000L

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
            if (onTv) StartScene()
            LaunchedEffect(firstStart) { if (firstStart == true) Start.ready = true }
            return@StreamDlTheme
        }
        // Started in a profile with a PIN: nothing of it is there before that was entered.
        val locked by app.profiles.locked.collectAsStateWithLifecycle()
        if (locked) {
            val known by app.userKnown.collectAsStateWithLifecycle()
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (known) Box(Modifier.arrowKeysMoveFocus()) { WhoPage(app, first = null, onBack = null) }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { SnackbarHost(snackbar) }
            }
            return@StreamDlTheme
        }
        TorrentQuestions()
        CancelQuestion(app)
        KeepUp(app)
        var connections by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            app.online.drop(1).filter { it }.collect {
                delay(500) // a new network needs a moment
                connections++
            }
        }
        if (LocalDesk.current != null) {
            val search: SearchViewModel = viewModel { SearchViewModel() }
            val recent: RecentSearchesViewModel = viewModel { RecentSearchesViewModel() }
            CompositionLocalProvider(LocalConnections provides connections) { DeskFrame(app, nav, start, snackbar, search, recent) { Pages(app, addons, nav, start, search, recent) } }
            return@StreamDlTheme
        }

        BoxWithConstraints(Modifier.fillMaxSize().then(if (onTv) Modifier.watched() else Modifier.background(MaterialTheme.colorScheme.background))) {
            // Everything on a television stands before one picture.
            if (onTv) {
                Watching()
                SceneLayer()
                // What the remote rests on may be opened next.
                LaunchedEffect(Unit) { resting.collect { if (it != null) TitleCache.askSoon(it.kind, it.id) } }
            }
            // The first page stands there, and nobody has opened anything yet: time for what the first film needs.
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(lifecycle) {
                if (onTv) snapshotFlow { Start.over }.first { it }
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    delay(WARMS_PLAYER_MS)
                    Platform.current.warmPlayer()
                }
            }
            val sizeClass = WindowSizeClass.calculateFromSize(DpSize(maxWidth, maxHeight))
            val wide = sizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            val topLevel = Tab.entries.any { it.route == route }
            // The channels have a page of their own there, when an addon brings some.
            val channels = if (onTv) viewModel(key = "live") { DiscoverViewModel(::isTelevision, waits = true, chosen = ChosenList(Platform.current.settings("live"))) } else null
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
            val barWidth = maxWidth
            val showRail = !onTv && wide && (topLevel || !lowWindow)

            Row(Modifier.fillMaxSize()) {
                if (showRail) {
                    val shown = remember { FocusRequester() }
                    // From the page, the remote comes to the tab that is open, not to the one beside it.
                    NavigationRail(if (onTv) Modifier.focusProperties { onEnter = { shown.requestFocus() } }.focusGroup() else Modifier, containerColor = Palette.Night) {
                        Spacer(Modifier.size(8.dp))
                        Tab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = (if (topLevel) route else parentTab) == tab.route,
                                onClick = { tabTap(tab) },
                                icon = { TabIcon(tab, activeCount) },
                                label = { TabLabel(tab) },
                                modifier = if ((if (topLevel) route else parentTab) == tab.route) Modifier.focusRequester(shown) else Modifier,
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
                    containerColor = if (onTv) Color.Transparent else MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.navigationBars,
                    snackbarHost = { SnackbarHost(snackbar) { if (onTv) TvNote(it.visuals.message) else Snackbar(it) } },
                    bottomBar = belowListenBar(atTheEdge = wide || !topLevel) {
                        if (!wide && topLevel) {
                            val tabTextScale = barTextScale(barWidth)
                            NavigationBar(
                                // A hairline between the page and the bar.
                                Modifier.drawWithContent {
                                    drawContent()
                                    drawRect(Palette.Line, size = Size(size.width, 1.dp.toPx()))
                                },
                                containerColor = Palette.Night, tonalElevation = 0.dp,
                            ) {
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
                    val coreError by app.coreError.collectAsStateWithLifecycle()
                    // On a television a page that opens has the remote, not the tabs beside it.
                    val page = remember { FocusRequester() }
                    var inPage by remember { mutableStateOf(false) }
                    if (onTv) LaunchedEffect(entry?.id) {
                        delay(450)
                        if (!inPage) page.requestFocus()
                    }
                    Box(Modifier.fillMaxSize().then(if (onTv) Modifier.givesWay() else Modifier).padding(padding).consumeWindowInsets(padding).focusRequester(page).onFocusChanged { inPage = it.hasFocus }.focusRestorer().takesClearedFocus()) {
                        CompositionLocalProvider(LocalFrontPage provides entry?.id, LocalConnections provides connections) { Pages(app, addons, nav, start, channels = channels) }
                        // An addon that brings channels: they are what it was installed for, and they have their own page.
                        if (channels != null) LaunchedEffect(channels) {
                            addons.added.collectLatest { url ->
                                val brought = withTimeoutOrNull(3_000) { channels.state.mapNotNull { s -> s.catalogs.firstOrNull { it.addonUrl == url } }.first() } ?: return@collectLatest
                                channels.selectCatalog(brought)
                                nav.goTab(Routes.LIVE)
                            }
                        }
                        // Over the page and after it: Up from the first thing on a page leads here.
                        if (onTv && coreError == null && (topLevel || route == Routes.SEARCH || route == Routes.LIVE || route == Routes.ADDONS)) {
                            val settings = route == Tab.Settings.route || route == Routes.ADDONS
                            val user by app.user.collectAsStateWithLifecycle()
                            val known by app.userKnown.collectAsStateWithLifecycle()
                            var account by remember { mutableStateOf(false) }
                            val search = BarPlace("Search", route == Routes.SEARCH) { nav.navigate(Routes.SEARCH) { launchSingleTop = true } }
                            val live = channels?.let { vm ->
                                val has by remember(vm) { vm.state.map { it.catalogs.isNotEmpty() }.distinctUntilChanged() }.collectAsStateWithLifecycle(vm.state.value.catalogs.isNotEmpty())
                                if (has || route == Routes.LIVE) BarPlace("Live", route == Routes.LIVE) { if (route != Routes.LIVE) nav.goTab(Routes.LIVE) } else null
                            }
                            val words = Tab.entries.filter { it != Tab.Settings }.map { tab -> BarPlace(tab.label, route == tab.route, activeCount.takeIf { tab == Tab.Downloads && it > 0 }?.toString()) { tabTap(tab) } }
                            TvBar(
                                places = words.take(1) + search + words.drop(1).take(1) + listOfNotNull(live) + words.drop(2),
                                ends = listOfNotNull(
                                    BarPlace(Tab.Settings.label, settings, icon = if (settings) House.settingsOn else House.settings) { tabTap(Tab.Settings) },
                                    if (!known) null else if (user == null) BarPlace("Sign in", false, icon = House.person, go = { nav.navigate(Routes.SIGN_IN) { launchSingleTop = true } }) else BarPlace("Account", account, icon = if (account) House.personOn else House.person) { account = true },
                                ),
                                shown = Scene.menu,
                            )
                            user?.let { if (account) AccountSheet(app, it, onDismiss = { account = false }) }
                        }
                    }
                }
            }
            if (onTv) StartScene()
        }
    }
}

/** All pages, and what opens over them. [search]: the one of the bar at the top, on a computer. */
@Composable
private fun Pages(app: AppViewModel, addons: AddonsViewModel, nav: NavHostController, start: String, search: SearchViewModel? = null, recent: RecentSearchesViewModel? = null, channels: DiscoverViewModel? = null) {
    val coreError by app.coreError.collectAsStateWithLifecycle()
    coreError?.let {
        MessageBox(Icons.Rounded.CloudOff, "The app could not start", detail = it)
        return
    }
    // Double taps during a transition must not navigate or pop twice.
    val open: (NavBackStackEntry) -> (String, String) -> Unit = { from ->
        { kind, id -> if (from.isFront()) nav.navigate(Routes.detail(kind, id)) }
    }
    val back: (NavBackStackEntry) -> () -> Unit = { from ->
        { if (from.isFront()) nav.popBackStack() }
    }
    val signIn = { nav.navigate(Routes.SIGN_IN) { launchSingleTop = true } }
    NavHost(
        navController = nav, startDestination = start,
        // The pages' own movements are for a tap on Back. This is the swipe: the page goes with the finger.
        predictivePopEnterTransition = { edge ->
            if (Platform.current.name == "iOS") DefaultNavTransitions.predictivePopEnterTransition(this, edge) else slideInHorizontally(swipe) { -it / 12 * away(edge) }
        },
        predictivePopExitTransition = { edge ->
            if (Platform.current.name == "iOS") DefaultNavTransitions.predictivePopExitTransition(this, edge) else slideOutHorizontally(swipe) { it * away(edge) }
        },
    ) {
        page(Tab.Home.route) {
            HomeScreen(
                app = app,
                onOpen = open(it),
                onSearch = { nav.navigate(Routes.SEARCH) { launchSingleTop = true } },
                onSeeAll = { query ->
                    if (channels != null && isTelevision(query.kind)) {
                        channels.apply(query)
                        nav.goTab(Routes.LIVE)
                    } else {
                        app.pendingDiscover.value = query
                        nav.goTab(Tab.Discover.route)
                    }
                },
                onOpenDownloads = { nav.goTab(Tab.Downloads.route) },
                onSignIn = signIn,
            )
        }
        page(Routes.SIGN_IN) {
            SignInScreen(app, onBack = back(it), onDone = back(it))
        }
        page(Routes.WHO) {
            WhoPage(app, first = it.arguments?.read { getStringOrNull("id") }, onBack = back(it))
        }
        page(Tab.Discover.route) {
            DiscoverScreen(app = app, onOpen = open(it), onSearch = { nav.navigate(Routes.SEARCH) { launchSingleTop = true } }, onOpenDownloads = { nav.goTab(Tab.Downloads.route) })
        }
        page(Tab.Library.route) {
            LibraryScreen(
                app = app, onOpen = open(it), onSignIn = signIn,
                onNewEpisodes = { nav.navigate(Routes.NEW_EPISODES) { launchSingleTop = true } },
                onBrowse = { nav.goTab(Tab.Home.route) },
            )
        }
        page(Routes.NEW_EPISODES) {
            NewEpisodesScreen(app = app, onOpen = open(it), onBack = back(it))
        }
        page(Tab.Downloads.route) { from ->
            DownloadsScreen(
                app = app,
                onOpenShow = { metaId -> if (from.isFront()) nav.navigate(Routes.offlineShow(metaId)) },
                onBrowse = { nav.goTab(Tab.Home.route) },
                onOpenTitle = open(from),
            )
        }
        page(Tab.Settings.route) {
            if (LocalDesk.current != null) DeskSettings(app, onSignIn = signIn) else SettingsScreen(app = app, addons = addons, onSignIn = signIn)
        }
        if (channels != null) page(Routes.LIVE) { TvLive(channels, onOpen = open(it)) }
        page(Routes.SEARCH) {
            if (search == null || recent == null) SearchScreen(onOpen = open(it), onBack = back(it))
            else SearchScreen(onOpen = open(it), onBack = back(it), vm = search, recentVm = recent)
        }
        page(Routes.DETAIL) { backStack ->
            DetailScreen(
                app = app,
                kind = backStack.arguments?.read { getStringOrNull("kind") }.orEmpty(),
                id = backStack.arguments?.read { getStringOrNull("id") }.orEmpty(),
                onBack = back(backStack),
                onOpenDownloads = { nav.goTab(Tab.Downloads.route) },
                onOtherTitle = { kind, id -> nav.navigate(Routes.detail(kind, id)) },
            )
        }
        page(Routes.ADDONS) { backStack ->
            if (LocalDesk.current != null) DeskAddons(addons, onAdd = { if (backStack.isFront()) nav.navigate(Routes.addAddon(null)) })
            else BrowseAddonsScreen(
                app = app,
                addons = addons,
                provides = Provides.of(backStack.arguments?.read { getStringOrNull("provides") }),
                onBack = back(backStack),
            )
        }
        // (Only a computer has this page.)
        page(Routes.ADD_ADDON) { backStack ->
            DeskAddAddon(app, addons, Provides.of(backStack.arguments?.read { getStringOrNull("provides") }))
        }
        page(Routes.OFFLINE_SHOW) { backStack ->
            OfflineShowScreen(
                app = app,
                metaId = backStack.arguments?.read { getStringOrNull("metaId") }.orEmpty(),
                onBack = back(backStack),
                onOpenTitle = open(backStack),
            )
        }
    }
    val asked by app.profiles.asked.collectAsStateWithLifecycle()
    LaunchedEffect(asked) {
        asked?.let { nav.navigate(Routes.who(it)) { launchSingleTop = true } }
        app.profiles.asked.value = null
    }
    val edited by app.profiles.edited.collectAsStateWithLifecycle()
    edited?.let { edit -> key(edit) { ProfileSheet(app, edit.profile, onClose = { app.profiles.edited.value = null }) } }
    // Another profile: every page is of the one before.
    LaunchedEffect(nav) {
        var before: String? = null
        app.user.map { it?.id }.distinctUntilChanged().collect { id ->
            if (before != null && id != null) {
                app.pendingDiscover.value = null
                PlayerLauncher.otherStreamsShown()
                search?.setQuery("")
                recent?.reload()
                nav.startAgain(start)
            }
            before = id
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

/** A tab's name under its icon. Five tabs share a phone's width: [most], and only as large as the longest of them fits. */
@Composable
private fun TabLabel(tab: Tab, most: Float = BAR_TEXT_MOST) {
    TextScale(most) { Text(tab.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
}

private val TabNames = Tab.entries.map { it.label }

/** How large the names in the bar at the bottom can be, [bar] being its width. */
@Composable
private fun barTextScale(bar: Dp): Float =
    // Between two tabs the bar keeps 8 dp free; 2 dp more, for what a phone's font rounds up.
    fittingTextScale(TabNames, MaterialTheme.typography.labelMedium, (bar.value - 8 * (TabNames.size - 1)) / TabNames.size - 2)

@Composable
private fun TabIcon(tab: Tab, activeDownloads: Int) {
    if (tab == Tab.Downloads && activeDownloads > 0) {
        // The count sits off the icon's corner, not on the arrow.
        BadgedBox(
            badge = {
                Badge(containerColor = Palette.Amber, contentColor = Palette.Ink, modifier = Modifier.offset(x = 6.dp, y = (-4).dp)) {
                    TextScale { Text(activeDownloads.toString()) }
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

/** Even: how far the page is follows the finger, and once that has let go the rest takes no longer than this. */
private val swipe = tween<IntOffset>(200, easing = LinearEasing)

private const val RIGHT_EDGE = 1 // NavigationEvent.EDGE_RIGHT

/** Away from the edge the finger came from: 1 is to the right. */
private fun away(edge: Int): Int = if (edge == RIGHT_EDGE) -1 else 1

/**
 * A page of the app. Tabs and the search fade; a page that opens on top of another comes in from the
 * side and goes back there, the one below moves a little with it. Only the upper one fades: with both
 * half there, the screen would go dark for a moment. Only shifts and fades: nothing is
 * laid out again while they move. (An iPhone has its own movement for this, which follows the finger.)
 */
private fun NavGraphBuilder.page(route: String, content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit) = composable(
    route,
    enterTransition = {
        when (move(targetState)) {
            Move.Fade -> if (onTv) fadeIn(tween(220, delayMillis = 60)) else fadeIn(tween(fadeMillis))
            Move.Push -> slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(200))
            Move.System -> null
        }
    },
    exitTransition = {
        when (move(targetState)) {
            Move.Fade -> if (onTv) fadeOut(tween(120)) else fadeOut(tween(1, delayMillis = fadeMillis))
            Move.Push -> slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { -it / 12 }
            Move.System -> null
        }
    },
    popEnterTransition = {
        when (move(initialState)) {
            Move.Fade -> if (onTv) fadeIn(tween(200, delayMillis = 60)) else EnterTransition.None
            Move.Push -> slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 12 }
            Move.System -> null
        }
    },
    popExitTransition = {
        when (move(initialState)) {
            Move.Fade -> fadeOut(tween(minOf(120, fadeMillis)))
            Move.Push -> slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(180))
            Move.System -> null
        }
    },
    // Not see-through: two pages lie over each other while one of them moves.
    content = { entry ->
        val scope = this
        if (onTv) {
            CompositionLocalProvider(LocalInFront provides (LocalFrontPage.current == entry.id)) {
                if (route !in TitledPages) Show(null, Plan.Dark)
                scope.content(entry)
            }
        } else Box(Modifier.fillMaxSize().then(if (LocalDesk.current == null) Modifier.background(MaterialTheme.colorScheme.background) else Modifier.onGround().padding(besideBars(route)))) { scope.content(entry) }
    },
)

/** The page the user is on, while another one goes. */
private val LocalFrontPage = compositionLocalOf<String?> { null }

/** On a television these say themselves what stands behind them; the others have nothing there. */
private val TitledPages = setOf(Tab.Home.route, Tab.Discover.route, Tab.Library.route, Routes.SEARCH, Routes.DETAIL)

private enum class Move { Fade, Push, System }

/** How long tabs take to change. A click on a computer wants its page now. */
private val fadeMillis: Int get() = if (Platform.current.name == "iOS" || Platform.current.name == "Android") 150 else 60

/** By the page [top] that comes or goes over the other. */
private fun move(top: NavBackStackEntry): Move = when {
    onTv || top.destination.route == Routes.SEARCH || Tab.entries.any { it.route == top.destination.route } -> Move.Fade
    Platform.current.name == "iOS" -> Move.System
    Platform.current.name == "Android" -> Move.Push
    // A page as large as a computer's window does not go sideways.
    else -> Move.Fade
}

internal fun NavHostController.goTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** As after a start, on Home. */
private fun NavHostController.startAgain(start: String) {
    (Tab.entries.map { it.route } + Routes.ADDONS).forEach { clearBackStack(it) }
    navigate(start) { popUpTo(graph.findStartDestination().id) { inclusive = true } }
    if (start != Tab.Home.route) goTab(Tab.Home.route)
}

private fun activeDownloads(items: List<DownloadItem>): Int =
    items.count { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.PREPARING }
