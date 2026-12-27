package dev.streamdl.app.ui.discover

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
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
import dev.streamdl.app.ui.common.NoPicture
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Prose
import dev.streamdl.app.ui.desk.Raised
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.detail.targetOf
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.DownloadDone
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.icons.VideoLibrary
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.Ring
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Discover on a computer: the lists of what is shown, its posters, and what the chosen title is about beside them.

/** A narrower window has no room for the details beside three posters: a click opens a title there. */
private const val BESIDE = 860

/** So long a title is looked at before its pictures and then its details are asked for: not of all that are passed. */
private const val PICTURES_MS = 180L
private const val DETAILS_MS = 250L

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

    /** [clicked]: it was meant, and not one of many the keys go over. */
    fun choose(item: MetaPreview?, clicked: Boolean) {
        val before = _state.value.item
        if (item?.id == before?.id && item?.kind == before?.kind) return
        job?.cancel()
        _state.value = Chosen(item, item?.let { TitleCache.details(it.kind, it.id) })
        if (item == null) return
        job = viewModelScope.launch {
            if (!clicked) delay(PICTURES_MS)
            _state.update { it.copy(pictures = true) }
            lookInLibrary()
            delay(DETAILS_MS)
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
    LaunchedEffect(state.loading) { if (state.loading) place.go(0) }
    LaunchedEffect(state.items, beside) {
        if (beside) snapshotFlow { state.items.getOrNull(place.index) }.collect { chosen.choose(it, place.clicked) }
    }
    val online by app.online.collectAsStateWithLifecycle()
    LaunchedEffect(online) { if (online) chosen.again() }
    val open: (MetaPreview) -> Unit = {
        TitleCache.tapped(it)
        onOpen(it.kind, it.id)
    }
    when {
        state.catalog == null && state.ready && state.error != null && !reconnecting ->
            return MessageBox(Icons.Rounded.CloudOff, "Could not load the catalogs", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
        state.catalog == null && state.ready && state.error == null ->
            return MessageBox(Icons.Rounded.Extension, "No catalogs", actionLabel = "Browse addons", onAction = { AppLinks.browseAddons(Provides.Catalogs) })
    }
    val nothing = !asking && state.ready && state.items.isEmpty()
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Lists(state, vm, Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 8.dp, bottom = 12.dp))
            ScrolledLine(grid)
            val failed = nothing && state.error != null
            when {
                failed -> MessageBox(Icons.Rounded.CloudOff, "Could not load this catalog", detail = state.error, actionLabel = "Try again", onAction = vm::retry)
                nothing -> MessageBox(Icons.Rounded.Extension, "Nothing here")
                else -> {
                    // The next page is asked for two rows before the end of what is here.
                    LaunchedEffect(state.nextSkip, state.items.size, state.hasMore) {
                        if (!state.hasMore) return@LaunchedEffect
                        snapshotFlow { grid.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) + 2 * it.maxSpan >= state.items.size } }.first { it }
                        vm.loadMore()
                    }
                    PosterGrid(
                        state.items, id = { it.id }, name = { it.name }, place, grid, marked = beside,
                        onClick = { index ->
                            val item = state.items[index]
                            if (!beside || place.index == index) open(item)
                            place.go(index, clicked = true)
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
                    ) { item, ring, onClick ->
                        TitlePoster(
                            item.poster, item.name, item.kind, item.posterShape, ring, onClick, year = item.year?.toString(), asText = remember(item.poster, item.name, item.kind) { item.showsAsText() },
                        )
                    }
                }
            }
        }
        // Without a title there is nothing to tell about.
        if (beside && !nothing) {
            val now by chosen.state.collectAsStateWithLifecycle()
            About(app, chosen, now, onOpen = open, onOpenDownloads, Modifier.padding(top = 4.dp, end = 16.dp, bottom = 16.dp).width(320.dp).fillMaxHeight())
        }
    }
}

/** Type, catalog and genre: each only where there is something to choose. */
@Composable
private fun Lists(state: DiscoverState, vm: DiscoverViewModel, modifier: Modifier) {
    Row(modifier.height(32.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val catalog = state.catalog ?: return@Row
        val one = Modifier.weight(1f, fill = false)
        if (state.kinds.size > 1) PickList("Type", Kinds.label(catalog.kind), one) { state.kinds.map { kind -> Pick(Kinds.label(kind), chosen = kind == state.kind) { vm.selectKind(kind) } } }
        val catalogs = state.catalogsOfKind
        val labels = remember(catalogs) { chipLabels(catalogs) }
        if (catalogs.size > 1 || catalogs.none { it.key() == catalog.key() }) PickList("Catalog", labels[catalog.key()] ?: catalog.name, one) {
            catalogs.map { Pick(labels[it.key()] ?: it.name, chosen = it.key() == catalog.key()) { if (it.key() != catalog.key()) vm.selectCatalog(it) } }
        }
        val genres = remember(catalog) { catalog.genres.distinct() }
        if (genres.isNotEmpty()) PickList("Genre", state.genre ?: ALL_GENRES, one) {
            buildList {
                if (!catalog.genreRequired) add(Pick(ALL_GENRES, chosen = state.genre == null) { vm.showGenre(null) })
                genres.forEach { add(Pick(it, chosen = it == state.genre) { vm.showGenre(it) }) }
            }
        }
    }
}

private const val ALL_GENRES = "All genres"

/** What the chosen title is about, and what can be done with it. */
@Composable
private fun About(app: AppViewModel, vm: ChosenViewModel, now: Chosen, onOpen: (MetaPreview) -> Unit, onOpenDownloads: () -> Unit, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Palette.Night)) {
        val item = now.item ?: return@Column
        val meta = now.meta
        val channel = remember(item, meta) { meta?.isChannelPage(LiveTitles.shared.isLive(meta.id), Clock.System.now()) ?: Kinds.isOnAir(item.kind) }
        // Each title from its top.
        val scroll = remember(item.id) { ScrollState(0) }
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            Picture(item, meta, channel, now.pictures)
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 156.dp, bottom = 12.dp)) {
                Name((meta?.logo?.takeIf { it.isNotBlank() } ?: item.logo).takeIf { now.pictures && !channel }, meta?.name ?: item.name)
                val year = meta?.releaseInfo ?: item.releaseInfo ?: (meta?.year ?: item.year)?.toString()
                Facts(listOfNotNull(year, meta?.runtime).filter { !channel && it.isNotBlank() }, (meta?.imdbRating ?: item.imdbRating)?.takeIf { it.isNotBlank() })
                val genres = meta?.genres?.takeIf { it.isNotEmpty() } ?: item.genres
                if (genres.isNotEmpty()) Text(genres.take(4).joinToString(", "), style = DeskText.Body, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                val description = meta?.description?.takeIf { it.isNotBlank() } ?: item.description
                if (!description.isNullOrBlank()) Text(description, style = DeskText.Body, color = Prose, modifier = Modifier.padding(top = 12.dp))
                Column(Modifier.padding(top = 12.dp)) {
                    People("With", meta?.cast.orEmpty().take(5))
                    People("Directed by", meta?.directors.orEmpty().take(3))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val listen = Kinds.isSoundOnly(item.kind)
            DeskButton(if (listen) "Listen" else "Watch", Modifier.weight(1f), icon = Icons.Rounded.PlayArrow, main = true) { onOpen(item) }
            val series = if (meta != null) meta.defaultVideoId == null && meta.videos.isNotEmpty() else item.kind == "series"
            if (!series && !channel) FilmDownload(app, meta, onOpenDownloads)
            SquareButton(
                if (now.inLibrary) Icons.Rounded.VideoLibrary else Icons.Rounded.Add, if (now.inLibrary) "Remove from the library" else "Add to the library", size = 36.dp,
                tint = if (now.inLibrary) Palette.Amber else Palette.Text, back = Raised, enabled = !now.libraryBusy,
            ) { vm.toggleLibrary(app::say) }
            val uriHandler = LocalUriHandler.current
            val trailer = meta?.trailerUrl
            // (It keeps its place while it is not known whether there is one.)
            if (!channel) SquareButton(Icons.Rounded.Movie, "Trailer", size = 36.dp, back = Raised, enabled = trailer != null) {
                if (trailer != null && !uriHandler.openOutside(trailer)) app.say("No app can open the trailer")
            }
        }
    }
}

@Composable
private fun Picture(item: MetaPreview, meta: MetaDetail?, channel: Boolean, wanted: Boolean) {
    val back = (meta?.background ?: item.background)?.takeIf { it.isNotBlank() }
    val poster = (item.poster ?: meta?.poster)?.takeIf { it.isNotBlank() }
    var failed by remember(back) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(190.dp)) {
        if (wanted) key(item.id) {
            val picture = back?.takeIf { !failed } ?: poster
            if ((back == null || failed) && (channel || Kinds.hasLogo(item.kind))) WidePicture(item.kind, null, poster ?: item.logo, item.name, Modifier.matchParentSize(), logo = true)
            else if (picture == null) NoPicture(Modifier.matchParentSize())
            else AsyncImage(
                imageModel(picture), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.6f), onError = { failed = true }, modifier = Modifier.matchParentSize(),
            )
        }
        Spacer(Modifier.matchParentSize().drawWithCache {
            val shade = Brush.verticalGradient(0.4f to Palette.Night.copy(alpha = 0f), 1f to Palette.Night)
            onDrawBehind { drawRect(shade) }
        })
    }
}

/** As its own lettering once that is there, until then as text. The room is the same. */
@Composable
private fun Name(logo: String?, name: String) {
    var shown by remember(logo) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 74.dp), contentAlignment = Alignment.BottomStart) {
        if (!shown) Text(name, style = DeskText.Page, color = Palette.Text, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (!logo.isNullOrBlank()) AsyncImage(
            imageModel(logo), contentDescription = name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, onSuccess = { shown = true }, modifier = Modifier.width(230.dp).height(74.dp),
        )
    }
}

@Composable
private fun Facts(facts: List<String>, rating: String?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        facts.forEach { Text(it, style = DeskText.Body, color = Palette.TextDim) }
        if (rating != null) Text(
            remember(rating) {
                buildAnnotatedString {
                    append("IMDb ")
                    withStyle(SpanStyle(color = Palette.Text, fontWeight = FontWeight.SemiBold)) { append(rating) }
                }
            },
            style = DeskText.Body, color = Palette.TextDim,
        )
    }
}

@Composable
private fun People(what: String, names: List<String>) {
    if (names.isNotEmpty()) Text("$what ${names.joinToString(", ")}", style = DeskText.Under.copy(lineHeight = DeskText.Body.lineHeight), color = Palette.TextFaint, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

/** The film's download, where the app picks the stream. [meta]: null until it is known. */
@Composable
private fun FilmDownload(app: AppViewModel, meta: MetaDetail?, onShow: () -> Unit) {
    val video = meta?.let { it.defaultVideoId ?: it.id }
    val items by rememberDownloads(app, meta?.id, video) { it.metaId == meta?.id && it.videoId == video }
    val files by app.offlineFiles.collectAsStateWithLifecycle()
    val picking by app.picking.collectAsStateWithLifecycle()
    val key = if (meta != null && video != null) offlineKey(meta.id, video) else null
    val saved = key != null && key in files
    val item = items.firstOrNull()
    val ready = meta != null
    when (val arrow = arrowState(item.takeIf { !saved }, done = saved, starting = key != null && key in picking)) {
        ArrowState.Idle -> SmallButton(Icons.Rounded.Download, "Download", Palette.Text, ready) {
            if (meta != null) app.smartDownload(targetOf(meta, null).snapshot, meta.runtime) { reason -> app.say("${meta.name} was not downloaded. ${reason ?: "No streams were found."}") }
        }
        ArrowState.Starting -> Box(Modifier.size(36.dp).clip(RoundedCornerShape(7.dp)).background(Raised), contentAlignment = Alignment.Center) { SmallWait(Modifier.semantics { contentDescription = "Finding a stream" }) }
        ArrowState.Queued -> SmallButton(Icons.Rounded.Schedule, "Queued", Palette.Text, ready, onShow)
        is ArrowState.Running -> {
            val source = remember { MutableInteractionSource() }
            val part = "${(arrow.progress * 100).toInt()}%"
            Box(Modifier.size(36.dp).press(source = source, onClick = onShow).background(Raised).semantics { contentDescription = "Downloading, $part" }, contentAlignment = Alignment.Center) {
                Ring(arrow.progress, Palette.Amber, 22.dp)
                Hint(part, source)
            }
        }
        is ArrowState.Paused -> SmallButton(Icons.Rounded.Pause, "Paused", Palette.Text, ready) { item?.let { app.resume(it.id) } }
        ArrowState.Failed -> SmallButton(Icons.Rounded.Refresh, "Failed", Palette.Rose, ready) { item?.let { app.retry(it.id) } }
        ArrowState.Done -> SmallButton(Icons.Rounded.DownloadDone, "Downloaded", Palette.Mint, ready, onShow)
    }
}

@Composable
private fun SmallButton(icon: ImageVector, name: String, tint: Color, enabled: Boolean, onClick: () -> Unit) = SquareButton(icon, name, size = 36.dp, tint = tint, enabled = enabled, back = Raised, onClick = onClick)
