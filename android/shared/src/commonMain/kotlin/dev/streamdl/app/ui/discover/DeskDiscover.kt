package dev.streamdl.app.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.isChannelPage
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.Credit
import dev.streamdl.app.ui.desk.Credits
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Fade
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Prose
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.TopHeight
import dev.streamdl.app.ui.desk.reaches
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.detail.targetOf
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Discover on a computer: the lists of what is shown, its posters, and what the chosen title is about beside them.

/** A narrower window has no room for the details beside three posters: a click opens a title there. */
private const val BESIDE = 1150

/** The column of the details, and what is free before it. */
private val AboutWidth = 500.dp
private val AboutGap = 60.dp

/** So long the keys rest on a title before its pictures and details are asked for: not of all that are passed. */
private const val PASSED_MS = 120L

/** What is known of the chosen title. */
internal data class Chosen(
    val item: MetaPreview? = null,
    val meta: MetaDetail? = null,
    /** It is not just passed: its own pictures are shown. */
    val pictures: Boolean = false,
    val inLibrary: Boolean = false,
    val libraryBusy: Boolean = false,
)

internal class ChosenViewModel : ViewModel() {
    private val _state = MutableStateFlow(Chosen())
    val state: StateFlow<Chosen> = _state
    private var job: Job? = null

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            core.events.collect { if (it is CoreEvent.LibraryChanged) lookInLibrary() }
        }
    }

    /** [passing]: it may be one of many the keys go over. */
    fun choose(item: MetaPreview?, passing: Boolean) {
        val before = _state.value.item
        if (item?.id == before?.id && item?.kind == before?.kind) return
        job?.cancel()
        _state.value = Chosen(item, item?.let { TitleCache.details(it.kind, it.id) }, pictures = !passing)
        if (item == null) return
        job = viewModelScope.launch {
            if (passing) delay(PASSED_MS)
            _state.update { it.copy(pictures = true) }
            launch { lookInLibrary() }
            load(item)
        }
    }

    /** The details did not come, and there is a connection again. */
    fun again() {
        val s = _state.value
        val item = s.item ?: return
        if (s.meta == null && job?.isActive != true) job = viewModelScope.launch { load(item) }
    }

    private suspend fun load(item: MetaPreview) {
        if (_state.value.meta != null) return
        try {
            val meta = CoreProvider.await().meta(item.kind, item.id)
            // Its page opens with them.
            TitleCache.loaded(item.kind, item.id, meta)
            _state.update { if (it.item?.id == item.id) it.copy(meta = meta) else it }
        } catch (t: Throwable) {
            // What the catalog says of it stays.
            if (t is CancellationException) throw t
        }
    }

    private suspend fun lookInLibrary() {
        val id = _state.value.let { it.meta?.id ?: it.item?.id } ?: return
        try {
            val there = withContext(ioDispatcher) { CoreProvider.await().titleState(id) }.inLibrary
            _state.update { if (it.libraryBusy || (it.meta?.id != id && it.item?.id != id)) it else it.copy(inLibrary = there) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
        }
    }

    fun toggleLibrary(onError: (String) -> Unit) {
        val s = _state.value
        val item = s.item ?: return
        val id = s.meta?.id ?: item.id
        val add = !s.inLibrary
        _state.update { it.copy(libraryBusy = true) }
        viewModelScope.launch {
            var done = false
            try {
                val core = CoreProvider.await()
                if (add) core.addToLibrary(item.kind, id) else core.removeFromLibrary(id)
                done = true
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                onError(t.userMessage())
            }
            _state.update { if (it.item?.id != item.id) it else it.copy(libraryBusy = false, inLibrary = if (done) add else it.inLibrary) }
        }
    }
}

/** [asking]: the catalog is on its way. */
@Composable
internal fun DeskDiscover(
    app: AppViewModel, state: DiscoverState, vm: DiscoverViewModel, grid: LazyGridState, asking: Boolean, reconnecting: Boolean, light: State<Float>,
    onOpen: (kind: String, id: String) -> Unit, onOpenDownloads: () -> Unit, chosen: ChosenViewModel = viewModel { ChosenViewModel() },
) {
    val beside = windowDp().width >= BESIDE
    val place = rememberSaveable(saver = GridPlace.Saver) { GridPlace() }
    // Another catalog starts with its first title.
    OnNewList(state.lists) { place.go(0) }
    LaunchedEffect(state.items, beside) {
        if (beside) snapshotFlow { state.items.getOrNull(place.index) }.collect { chosen.choose(it, place.passing) }
    }
    val online by app.online.collectAsStateWithLifecycle()
    LaunchedEffect(online) { if (online) chosen.again() }
    val open: (MetaPreview) -> Unit = {
        TitleCache.tapped(it)
        onOpen(it.kind, it.id)
    }
    val nothing = !asking && state.ready && state.items.isEmpty()
    // Without a title there is nothing to tell about.
    val about = beside && !nothing
    val ground = LocalGround.current
    LaunchedEffect(about) { if (!about) ground.plain() }
    when {
        state.catalog == null && state.ready && state.error != null && !reconnecting ->
            return MessageBox(Ph.Offline, "Could not load the catalogs", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
        state.catalog == null && state.ready && state.error == null ->
            return MessageBox(Ph.Addons, "No catalogs", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = TopHeight, end = if (about) AboutWidth else 0.dp)) {
            val end = if (about) AboutGap else PageSide
            Heads(state, vm, end)
            val failed = nothing && state.error != null
            when {
                failed -> MessageBox(Ph.Offline, "Could not load this catalog", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
                nothing -> MessageBox(Ph.Addons, "Nothing here")
                else -> {
                    PosterGrid(
                        state.items, id = { it.id }, name = { it.name }, place, grid, marked = beside, end = end, usual = if (about) 230.dp else 190.dp, few = if (about) 5 else 1,
                        onClick = { index ->
                            val item = state.items[index]
                            if (!beside || place.index == index) open(item)
                            place.go(index)
                        },
                        onOpen = { open(state.items[it]) },
                        below = {
                            if (asking || !state.ready) blankPosters(light)
                            else if (state.hasMore || state.loadingMore) item(key = "more", span = { GridItemSpan(maxLineSpan) }, contentType = "more") {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { SmallWait() }
                            } else if (state.error != null) item(key = "moreError", span = { GridItemSpan(maxLineSpan) }, contentType = "moreError") {
                                Row(Modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                                    Text(state.error, style = DeskText.Body, color = Palette.Rose, modifier = Modifier.weight(1f, fill = false))
                                    DeskButton("Try again", onClick = vm::retry)
                                }
                            }
                        },
                    ) { item, ring, onClick -> TitlePoster(item, onClick, ring = ring) }
                }
            }
        }
        if (about) About(app, chosen, onOpen = open, onOpenDownloads, Modifier.align(Alignment.TopEnd))
    }
}

/** Type (the page's name), catalog and genre: each only where there is something to choose. */
@Composable
private fun Heads(state: DiscoverState, vm: DiscoverViewModel, end: Dp) {
    val catalog = state.catalog ?: return DeskHead(null, end = end)
    val one = state.kinds.size <= 1
    DeskHead(Kinds.label(catalog.kind).takeIf { one }, end = end) {
        if (!one) Select(Kinds.label(catalog.kind), Modifier.offset(x = (-12).dp).padding(end = 23.dp), name = "Type", style = DeskText.Page, gap = 14.dp) {
            state.kinds.map { kind -> MenuLine(Kinds.label(kind), chosen = kind == state.kind) { vm.selectKind(kind) } }
        }
        val catalogs = state.catalogsOfKind
        val labels = remember(catalogs) { chipLabels(catalogs) }
        if (catalogs.size > 1 || catalogs.none { it.key() == catalog.key() }) HeadSelect(labels[catalog.key()] ?: catalog.name, name = "Catalog") {
            catalogs.map { MenuLine(labels[it.key()] ?: it.name, chosen = it.key() == catalog.key()) { if (it.key() != catalog.key()) vm.selectCatalog(it) } }
        }
        val genres = remember(catalog) { catalog.genres.distinct() }
        if (genres.isNotEmpty()) HeadSelect(state.genre ?: ALL_GENRES, name = "Genre") {
            buildList {
                if (!catalog.genreRequired) add(MenuLine(ALL_GENRES, chosen = state.genre == null) { vm.showGenre(null) })
                genres.forEach { add(MenuLine(it, chosen = it == state.genre) { vm.showGenre(it) }) }
            }
        }
    }
}

private const val ALL_GENRES = "All genres"

/** What the chosen title is about, and what can be done with it. */
@Composable
private fun About(app: AppViewModel, vm: ChosenViewModel, onOpen: (MetaPreview) -> Unit, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val now by vm.state.collectAsStateWithLifecycle()
    val item = now.item
    val meta = now.meta
    val channel = remember(item, meta) { meta?.isChannelPage(LiveTitles.shared.isLive(meta.id), Clock.System.now()) ?: Kinds.isOnAir(item?.kind.orEmpty()) }
    // In a low window the text comes first.
    val window = windowDp().height
    val low = window < 900
    val art = if (low) window.dp * 0.54f else 560.dp
    Box(modifier.width(AboutWidth).fillMaxHeight()) {
        Picture(item, meta, channel, now.pictures, Modifier.fillMaxWidth().height(art))
        if (item == null) return@Box
        Column(Modifier.fillMaxHeight().padding(top = art - 133.dp, end = PageSide, bottom = if (low) 40.dp else 126.dp)) {
            TitleName((meta?.logo?.ifBlank { null } ?: item.logo).takeIf { now.pictures && !channel }, meta?.name ?: item.name, 360.dp, 130.dp, size = 64, meanwhile = true)
            val year = meta?.releaseInfo ?: item.releaseInfo ?: (meta?.year ?: item.year)?.toString()
            val rating = (meta?.imdbRating ?: item.imdbRating)?.ifBlank { null }?.let { "$it on IMDb" }
            FactsLine(if (channel) emptyList() else listOf(year, runtimeText(meta?.runtime), rating), size = 17, gap = 20.dp, Modifier.padding(top = 25.dp))
            (meta?.description?.ifBlank { null } ?: item.description?.ifBlank { null })?.let {
                Text(it, style = DeskText.Body, color = Prose, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(top = 12.dp))
            }
            WatchAndLibrary(item.kind, now.inLibrary, now.libraryBusy, { onOpen(item) }, { vm.toggleLibrary(app::say) }, Modifier.padding(top = 26.dp)) { if (!channel) More(app, item, meta, onOpenDownloads) }
        }
        if (!low) Credits(remember(meta) { creditsOf(meta) }, Modifier.align(Alignment.BottomStart).padding(bottom = 46.dp).width(440.dp), small = true)
    }
}

private fun creditsOf(meta: MetaDetail?): List<Credit> = buildList {
    meta?.cast.orEmpty().take(2).forEach { add(Credit(it)) }
    val directors = meta?.directors.orEmpty().take(2)
    if (directors.isNotEmpty()) add(Credit("directed by", link = true))
    directors.forEach { add(Credit(it)) }
}

/** The backdrop, else the poster; those of the title before stay while titles are only passed. */
@Composable
private fun Picture(item: MetaPreview?, meta: MetaDetail?, channel: Boolean, wanted: Boolean, modifier: Modifier) {
    val back = (meta?.background ?: item?.background)?.ifBlank { null }
    var failed by remember(back) { mutableStateOf(false) }
    var art by remember { mutableStateOf<String?>(null) }
    val logo = item != null && (back == null || failed) && (channel || Kinds.hasLogo(item.kind))
    if (wanted || item == null) art = if (logo) null else back.takeIf { !failed } ?: (item?.poster ?: meta?.poster)?.ifBlank { null }
    TitleArt(art, Fade.Column, BiasAlignment(0.24f, -0.6f), modifier, onFailed = { failed = true })
    if (logo && wanted) LogoPicture(item, modifier.padding(top = TopHeight, end = PageSide, bottom = 133.dp))
}

/** What else can be done with it: the film's download, where the app picks the stream, and the trailer. [meta]: null until it is known. */
@Composable
private fun More(app: AppViewModel, item: MetaPreview, meta: MetaDetail?, onOpenDownloads: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val series = if (meta != null) meta.defaultVideoId == null && meta.videos.isNotEmpty() else item.kind == "series"
    val trailer = meta?.trailerUrl
    Box(Modifier.reaches(15.dp)) {
        SquareButton(Ph.More, "More", size = 54.dp, enabled = meta != null && (!series || trailer != null)) { open = true }
        DeskMenu(open, onDismiss = { open = false }) {
            buildList {
                if (meta != null && !series) add(downloadLine(app, meta, onOpenDownloads))
                if (trailer != null) add(MenuLine("Trailer", Ph.Trailer) { if (!uriHandler.openOutside(trailer)) app.say("No app can open the trailer") })
            }
        }
    }
}

private fun downloadLine(app: AppViewModel, meta: MetaDetail, onShow: () -> Unit): MenuLine {
    val video = meta.defaultVideoId ?: meta.id
    val key = offlineKey(meta.id, video)
    val saved = key in app.offlineFiles.value
    val item = app.downloads.value.firstOrNull { it.metaId == meta.id && it.videoId == video }
    return when (val arrow = arrowState(item.takeIf { !saved }, done = saved, starting = key in app.picking.value)) {
        ArrowState.Idle -> MenuLine("Download", Ph.Download) {
            app.smartDownload(targetOf(meta, null).snapshot, meta.runtime) { reason -> app.say("${meta.name} was not downloaded. ${reason ?: "No streams were found."}") }
        }
        ArrowState.Starting -> MenuLine("Finding a stream", Ph.Download, run = onShow)
        ArrowState.Queued -> MenuLine("Pause the download", Ph.PauseLine) { item?.let { app.pressDownload(it.id) } }
        is ArrowState.Running -> MenuLine("Pause the download, ${(arrow.progress * 100).toInt()}%", Ph.PauseLine) { item?.let { app.pressDownload(it.id) } }
        is ArrowState.Paused -> MenuLine("Resume the download", Ph.Play) { item?.let { app.pressDownload(it.id) } }
        ArrowState.Failed -> MenuLine("Try the download again", Ph.Retry) { item?.let { app.pressDownload(it.id) } }
        ArrowState.Done -> MenuLine("Downloaded", Ph.Check, run = onShow)
    }
}
