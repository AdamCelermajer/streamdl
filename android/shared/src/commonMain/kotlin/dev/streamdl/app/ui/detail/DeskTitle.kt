package dev.streamdl.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.clockText
import dev.streamdl.app.live.onNow
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.releasedAt
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Prose
import dev.streamdl.app.ui.desk.Raised
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.SideWidth
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.TopHeight
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.pressWithMenu
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.episodes.DeviceOffset
import dev.streamdl.app.ui.episodes.notOutYet
import dev.streamdl.app.ui.episodes.releaseDay
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.ChevronLeft
import dev.streamdl.app.ui.icons.ChevronRight
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.List
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.icons.VideoLibrary
import dev.streamdl.app.ui.icons.Visibility
import dev.streamdl.app.ui.icons.VisibilityOff
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.DeskArrow
import dev.streamdl.app.ui.streams.SavedRow
import dev.streamdl.app.ui.streams.StreamPanel
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.streams.bottomLine
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// The page of a title on a computer: its picture over the whole window, what it is about at the lower
// left, and in a panel at the right what can be played, asked for at once. (By touch: DetailScreen.kt.)

/** From here on the episodes and the streams of one lie side by side. */
private const val SIDE_BY_SIDE = 1560

/** Less than this beside the side bar: the panel is under what the title is about. */
private const val TWO = 640

@Composable
internal fun DeskTitle(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, kind: String, onOpenDownloads: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val meta = state.meta ?: state.hint.takeIf { state.loading }
    val ready = state.meta != null
    val series = state.isSeries || (!ready && kind == "series")
    val window = windowDp()
    val room = window.width - SideWidth.value.toInt()
    val both = series && window.width >= SIDE_BY_SIDE
    OnDeskKey(DeskKeys.refresh) { vm.load(quiet = true) }

    // A film's streams are asked for at once, and with the room for it those of the episode that comes next.
    LaunchedEffect(state.meta?.id, state.channel, state.fromDevice, both) {
        val shown = vm.state.value
        val title = shown.meta ?: return@LaunchedEffect
        if (shown.fromDevice || streams.state.value.target != null) return@LaunchedEffect
        when {
            shown.channel -> streams.open(channelTargetOf(title))
            !shown.isSeries -> streams.open(targetOf(title, null))
            both -> shown.primaryEpisode?.let { streams.open(targetOf(title, it)) }
        }
    }
    // Something was watched: the list says until where, and with what.
    LaunchedEffect(state.meta?.resumePositionMs, state.meta?.resumeVideoId) { streams.lookAtLast() }

    Box(Modifier.fillMaxSize()) {
        if (meta != null) Backdrop(state.backdrop ?: meta.background, meta, state.channel, vm::backdropFailed)
        when {
            meta == null && !state.loading -> MessageBox(
                Icons.Rounded.CloudOff, "Could not open this title", Modifier.padding(start = SideWidth), detail = state.error, actionLabel = "Try again", onAction = { vm.load() },
            )
            room < TWO -> Column(Modifier.fillMaxSize().padding(start = SideWidth, top = TopHeight)) {
                if (meta != null) About(app, vm, streams, meta, ready, onOpenDownloads, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp))
                Panel(app, vm, streams, series, both, onOpenDownloads, Modifier.weight(1.3f).fillMaxWidth())
            }
            else -> Box(Modifier.fillMaxSize().padding(start = SideWidth)) {
                val panel = when {
                    both -> minOf(1010f, room * 0.62f)
                    window.width <= 1000 -> room * 0.54f
                    else -> 492f
                }
                val about = minOf(560f, room - panel - 48)
                if (meta != null) About(
                    app, vm, streams, meta, ready, onOpenDownloads,
                    Modifier.align(Alignment.BottomStart).padding(start = PageSide, bottom = 28.dp, top = TopHeight + 8.dp).width(about.dp),
                )
                Panel(app, vm, streams, series, both, onOpenDownloads, Modifier.align(Alignment.TopEnd).padding(top = 60.dp, end = 16.dp, bottom = 16.dp).width(panel.dp).fillMaxHeight().clip(RoundedCornerShape(12.dp)))
            }
        }
    }
}

/** The picture behind the whole window, dark where there is text on it. Asked for at the size it is shown in. */
@Composable
private fun Backdrop(source: String?, meta: MetaDetail, channel: Boolean, onFailed: () -> Unit) {
    val logo = channel || Kinds.hasLogo(meta.kind)
    if (source.isNullOrBlank() && logo) WidePicture(meta.kind, null, meta.poster ?: meta.logo, meta.name, Modifier.fillMaxSize(), logo = true)
    else AsyncImage(
        imageModel(source?.takeIf { it.isNotBlank() } ?: meta.poster), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(1f, -0.64f),
        onError = { onFailed() }, modifier = Modifier.fillMaxSize(),
    )
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val ink = Palette.Ink
            val left = Brush.horizontalGradient(0f to ink.copy(alpha = 0.77f), 0.26f to ink.copy(alpha = 0.4f), 0.56f to ink.copy(alpha = 0.07f), 1f to ink.copy(alpha = 0.07f))
            val below = Brush.verticalGradient(0.42f to ink.copy(alpha = 0f), 0.74f to ink.copy(alpha = 0.72f), 1f to ink.copy(alpha = 0.96f))
            val top = Brush.verticalGradient(0f to ink.copy(alpha = 0.69f), 1f to ink.copy(alpha = 0f), endY = 90.dp.toPx())
            onDrawBehind {
                drawRect(left)
                drawRect(below)
                drawRect(top, size = Size(size.width, 90.dp.toPx()))
            }
        },
    )
}

/** A title's name as its own lettering, or as text. */
@Composable
internal fun TitleLogo(logo: String?, name: String, width: Dp, height: Dp, modifier: Modifier = Modifier, style: TextStyle = Name) {
    var failed by remember(logo) { mutableStateOf(logo.isNullOrBlank()) }
    if (failed) Text(name, style = if (name.length > LONG_NAME) style.copy(fontSize = style.fontSize * 0.65f, lineHeight = style.lineHeight * 0.65f) else style, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = modifier)
    else AsyncImage(
        imageModel(logo), contentDescription = name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, onError = { failed = true },
        modifier = modifier.widthIn(max = width).fillMaxWidth().height(height),
    )
}

/** A name of more letters than this is written smaller. */
private const val LONG_NAME = 32

private val Name = TextStyle(fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)

/** Year, length, genres and the rating, beside each other as far as there is room. */
@Composable
internal fun Facts(year: String?, runtime: String?, genres: List<String>, links: Map<String, String>, rating: String?, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        listOfNotNull(year, runtime).filter { it.isNotBlank() }.forEach { Text(it, style = DeskText.Body, color = Palette.TextDim) }
        if (genres.isNotEmpty()) DeskNames("", genres.take(4), links, DeskText.Body, Palette.TextDim, Palette.TextDim)
        if (!rating.isNullOrBlank()) Text(
            buildAnnotatedString {
                append("IMDb\u00A0")
                withStyle(SpanStyle(color = Palette.Text, fontWeight = FontWeight.SemiBold)) { append(rating) }
            },
            style = DeskText.Body, color = Palette.TextDim,
        )
    }
}

/** [names] after [label]; those with an address in [links] can be clicked, and light up under the mouse. */
@Composable
internal fun DeskNames(label: String, names: List<String>, links: Map<String, String>, style: TextStyle, color: Color, linkColor: Color, modifier: Modifier = Modifier) {
    if (names.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    val text = remember(names, links, label) {
        buildAnnotatedString {
            append(label)
            names.forEachIndexed { i, name ->
                if (i > 0) append(", ")
                val url = links[name]
                if (url == null) withStyle(SpanStyle(color = linkColor)) { append(name) }
                else withLink(
                    LinkAnnotation.Clickable(
                        name, TextLinkStyles(SpanStyle(color = linkColor), focusedStyle = SpanStyle(color = Palette.Amber), hoveredStyle = SpanStyle(color = Palette.Text, textDecoration = TextDecoration.Underline)),
                    ) { uriHandler.openOutside(url) },
                ) { append(name) }
            }
        }
    }
    Text(text, style = style, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier)
}

@Composable
private fun About(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, ready: Boolean, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    // (The buttons may be a little wider than the text.)
    Column(modifier.verticalScroll(scroll)) {
        val text = Modifier.widthIn(max = 440.dp)
        TitleLogo(meta.logo.takeIf { !state.channel }, meta.name, 330.dp, 110.dp, text.padding(bottom = 14.dp))
        if (!state.channel) Facts(meta.releaseInfo ?: meta.year?.toString(), meta.runtime, meta.genres, remember(meta) { meta.linksOf("genres") }, meta.imdbRating, text)
        val onNow = remember(meta, state.channel) { if (state.channel) meta.onNow(Clock.System.now()) else null }
        if (onNow != null) {
            Text("On now: ${onNow.title}", style = DeskText.Strong, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = text)
            onNow.next?.let { Text("Next: $it", style = DeskText.Body, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = text) }
        }
        val description = meta.description
        if (!description.isNullOrBlank()) {
            var all by rememberSaveable(description) { mutableStateOf(false) }
            var cut by remember(description) { mutableStateOf(false) }
            Text(
                description, style = DeskText.Body, color = Prose, maxLines = if (all) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!all) cut = it.hasVisualOverflow },
                modifier = text.padding(vertical = 12.dp).then(if (cut || all) Modifier.press(4.dp, label = if (all) "Less" else "All of it") { all = !all } else Modifier),
            )
        }
        val people = DeskText.Body.copy(fontSize = 13.sp)
        DeskNames("With ", meta.cast.take(5), remember(meta) { meta.linksOf("cast") }, people, Palette.TextFaint, Palette.TextDim, text)
        DeskNames("Directed by ", meta.directors.take(3), remember(meta) { meta.linksOf("directors", "director") }, people, Palette.TextFaint, Palette.TextDim, text)
        val similar = remember(meta) { meta.linksOf("similar") }
        DeskNames("Similar: ", similar.keys.take(6), similar, people, Palette.TextFaint, Palette.TextDim, text)
        // (Online: its addon does not answer, or no longer knows the title.)
        if (state.fromDevice) Text(if (online) "Could not load the details." else "You are offline.", style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(top = 8.dp))
        // As high as the buttons that take its place.
        if (ready) Actions(app, vm, streams, meta, onOpenDownloads, Modifier.padding(top = 18.dp)) else Spacer(Modifier.height(54.dp))
    }
}

@Composable
private fun Actions(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val direct by remember(streams) { streams.state.map { it.directVideoId }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val series = state.isSeries
    val episode = state.primaryEpisode
    val videoId = state.primaryVideoId
    val offline = videoId?.let { offlineFiles[offlineKey(meta.id, it)] }
    val left = if (series && episode?.id != meta.resumeVideoId) 0 else meta.resumePositionMs
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Only what was begun goes on from here. The rest is played from the list.
        if (!state.channel && left > 0 && (series || offline != null || state.directVideoId == videoId)) DeskButton(
            if (series) listOfNotNull("Resume", episodeCode(episode?.season, episode?.episode)).joinToString(" ") else "Resume at ${clockText(left)}",
            icon = Icons.Rounded.PlayArrow, main = true, busy = direct != null && direct == videoId,
        ) {
            val target = targetOf(meta, episode)
            if (offline != null) PlayerLauncher.play(offlineRequest(target, offline)) else streams.resume(target)
        }
        if (state.fromDevice) return@FlowRow
        if (!series && !state.channel && videoId != null) FilmDownload(app, streams, meta, videoId, saved = offline != null, onOpenDownloads)
        SquareButton(
            if (state.inLibrary) Icons.Rounded.VideoLibrary else Icons.Rounded.Add, if (state.inLibrary) "Remove from the library" else "Add to the library", size = 36.dp,
            tint = if (state.inLibrary) Palette.Amber else Palette.Text, back = Raised, enabled = !state.libraryBusy,
        ) { vm.toggleLibrary(app::say) }
        if (!series && !state.channel) {
            // Played again part of the way: in progress, not watched. The mark settles it.
            val watched = state.movieWatched && meta.resumePositionMs <= 0
            SquareButton(Icons.Rounded.Visibility, if (watched) "Mark as not watched" else "Mark as watched", size = 36.dp, tint = if (watched) Palette.Amber else Palette.Text, back = Raised) {
                vm.setWatched(null, !watched, app::say)
            }
        }
        if (series) SeasonMark(app, vm)
        meta.trailerUrl?.let { trailer ->
            SquareButton(Icons.Rounded.Movie, "Trailer", size = 36.dp, back = Raised) { if (!uriHandler.openOutside(trailer)) app.say("No app can open the trailer") }
        }
        MoreButton(app, meta)
    }
}

/** The film's download, where the app picks the stream; when none fits, the list says why. */
@Composable
private fun FilmDownload(app: AppViewModel, streams: StreamsViewModel, meta: MetaDetail, videoId: String, saved: Boolean, onOpenDownloads: () -> Unit) {
    val picking by app.picking.collectAsStateWithLifecycle()
    val items by rememberDownloads(app, meta.id, videoId) { it.metaId == meta.id && it.videoId == videoId }
    val item = items.firstOrNull()
    when (val arrow = arrowState(item.takeIf { !saved }, done = saved, starting = offlineKey(meta.id, videoId) in picking)) {
        ArrowState.Idle -> DeskButton("Download", icon = Icons.Rounded.Download) {
            val target = targetOf(meta, null)
            app.smartDownload(target.snapshot, meta.runtime) { reason ->
                if (streams.state.value.target == target) streams.notice(reason ?: "No streams were found.") else app.say("${target.title} was not downloaded. ${reason ?: "No streams were found."}")
            }
        }
        ArrowState.Starting -> DeskButton("Download", busy = true) {}
        ArrowState.Queued -> DeskButton("Queued", icon = Icons.Rounded.Schedule, onClick = onOpenDownloads)
        is ArrowState.Running -> DeskButton("${(arrow.progress * 100).toInt()}%", icon = Icons.Rounded.Download, onClick = onOpenDownloads)
        is ArrowState.Paused -> DeskButton("Paused", icon = Icons.Rounded.Pause) { item?.let { app.resume(it.id) } }
        ArrowState.Failed -> DeskButton("Failed", icon = Icons.Rounded.Refresh) { item?.let { app.retry(it.id) } }
        ArrowState.Done -> DeskButton("Downloaded", icon = Icons.Rounded.Check, onClick = onOpenDownloads)
    }
}

/** Marks the season that is shown. Asked first: it is many at once. */
@Composable
private fun SeasonMark(app: AppViewModel, vm: DetailViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        SquareButton(Icons.Rounded.Visibility, "Mark as watched", size = 36.dp, back = Raised) { open = true }
        DeskMenu(open, onDismiss = { open = false }) {
            val state = vm.state.value
            val videos = state.meta?.videos.orEmpty()
            state.episodes.lastOrNull()?.let { markChoices(videos, it, Clock.System.now()).drop(1) }.orEmpty().ifEmpty { state.episodes.firstOrNull()?.let { markChoices(videos, it, Clock.System.now()) }.orEmpty() }
                .map { choice -> MenuLine(if (choice.label == UP_TO_HERE) "Mark all up to here as watched" else choice.label) { vm.setWatched(choice.videos, choice.watched, app::say) } }
        }
    }
}

private const val UP_TO_HERE = "Mark all up to here"

/** Its pages elsewhere. */
@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
private fun MoreButton(app: AppViewModel, meta: MetaDetail) {
    val imdb = meta.imdbUrl
    val share = meta.shareUrl
    if (imdb == null && share == null) return
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    var open by remember { mutableStateOf(false) }
    Box {
        SquareButton(Icons.Rounded.MoreVert, "More", size = 36.dp, back = Raised) { open = true }
        DeskMenu(open, onDismiss = { open = false }) {
            listOfNotNull(
                imdb?.let { MenuLine("Open on IMDb") { if (!uriHandler.openOutside(it)) app.say("No browser can open this page") } },
                share?.let {
                    MenuLine("Copy link") {
                        clipboard.setText(AnnotatedString(it))
                        app.say("Link copied")
                    }
                },
            )
        }
    }
}

/** What can be played: the streams of a film, or the episodes and the streams of the one that was clicked. */
@Composable
private fun Panel(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, series: Boolean, both: Boolean, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val video by remember(streams) { streams.state.map { it.target?.snapshot }.distinctUntilChanged() }.collectAsStateWithLifecycle(streams.state.value.target?.snapshot)
    val meta = state.meta
    // Where this video was left.
    val stoppedAt = if (meta != null && (!series || meta.resumeVideoId == video?.videoId)) meta.resumePositionMs else 0
    Row(modifier.background(Color(0xE612100E))) {
        if (!series) {
            if (video != null) StreamPanel(app, streams, stoppedAt, onOpenDownloads, Modifier.fillMaxSize())
            else if (state.fromDevice && meta != null) SavedFilm(app, meta) else Waits()
            return@Row
        }
        var last by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(video?.videoId) { video?.let { last = it.videoId } }
        if (both || video == null) Episodes(app, vm, streams, video?.videoId, last, onOpenDownloads, Modifier.weight(1f).fillMaxHeight())
        if (both) Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.Line))
        val shown = video
        if (shown != null) {
            // Escape and the mouse's own button go back to the episodes first.
            if (!both) LocalDesk.current?.OnBack { streams.close() }
            Column(Modifier.weight(1.1f).fillMaxHeight()) {
                EpisodeHead(app, vm, streams, shown, both)
                StreamPanel(app, streams, stoppedAt, onOpenDownloads, Modifier.weight(1f))
            }
        } else if (both) Box(Modifier.weight(1.1f))
    }
}

@Composable
private fun Waits() = Box(Modifier.fillMaxSize().padding(20.dp)) { SmallWait() }

/** Offline: the film that is here. */
@Composable
private fun SavedFilm(app: AppViewModel, meta: MetaDetail) {
    val target = remember(meta) { targetOf(meta, null) }
    val files by app.offlineFiles.collectAsStateWithLifecycle()
    val file = files[offlineKey(meta.id, target.snapshot.videoId)] ?: return
    Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) { SavedRow(file, meta.resumePositionMs) { PlayerLauncher.play(offlineRequest(target, file)) } }
}

/** The episode whose streams are shown, and the way to those beside it. */
@Composable
private fun EpisodeHead(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, video: MetaSnapshot, both: Boolean) {
    val state by vm.state.collectAsStateWithLifecycle()
    val meta = state.meta ?: return
    // All of the series, the specials last.
    val all = remember(meta.videos, state.seasons) { (if (state.seasons.isEmpty()) meta.videos else state.seasons.flatMap { s -> meta.videos.filter { it.season == s } }).distinctBy { it.id } }
    val at = all.indexOfFirst { it.id == video.videoId }
    val go: (Int) -> Unit = { by ->
        all.getOrNull(at + by)?.let { next ->
            next.season?.let { if (it != state.season) vm.selectSeason(it) }
            streams.open(targetOf(meta, next))
        }
    }
    Row(Modifier.fillMaxWidth().height(52.dp).padding(start = if (both) 20.dp else 12.dp, end = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        // (The row with the focus is gone.)
        val back = remember { FocusRequester() }
        val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
        if (!both) LaunchedEffect(Unit) { if (byKeys) back.requestFocus() }
        if (!both) SquareButton(Icons.AutoMirrored.Rounded.ArrowBack, "Episodes", Modifier.focusRequester(back), tint = Palette.TextDim) { streams.close() }
        Text(
            buildAnnotatedString {
                video.episode?.let { withStyle(SpanStyle(color = Palette.TextFaint)) { append("$it  ") } }
                append(video.episodeTitle?.takeIf { it.isNotBlank() } ?: episodeCode(video.season, video.episode).orEmpty())
            },
            style = DeskText.Head, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = if (both) 0.dp else 4.dp),
        )
        SquareButton(Icons.Rounded.ChevronLeft, "Episode before", tint = Palette.TextDim, enabled = at > 0) { go(-1) }
        SquareButton(Icons.Rounded.ChevronRight, "Next episode", tint = Palette.TextDim, enabled = at >= 0 && at < all.lastIndex) { go(1) }
    }
}

private fun seasonName(season: Int) = if (season == 0) "Specials" else "Season $season"

@Composable
private fun Episodes(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, chosen: String?, last: String?, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val meta = state.meta
    // Back from its streams: the keys go on where they were.
    val back = remember { FocusRequester() }
    var giveBack by remember { mutableStateOf(chosen == null && last != null) }
    val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    Column(modifier) {
        if (meta == null) return@Column Waits()
        if (state.seasons.isNotEmpty()) Row(Modifier.fillMaxWidth().height(52.dp).bottomLine().padding(horizontal = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            val at = state.seasons.indexOf(state.season)
            Select(seasonName(state.season ?: state.seasons.first())) { state.seasons.map { season -> MenuLine(seasonName(season), chosen = season == state.season) { vm.selectSeason(season) } } }
            Spacer(Modifier.weight(1f))
            SquareButton(Icons.Rounded.ChevronLeft, "Season before", tint = Palette.TextDim, enabled = at > 0) { vm.selectSeason(state.seasons[at - 1]) }
            SquareButton(Icons.Rounded.ChevronRight, "Next season", tint = Palette.TextDim, enabled = at in 0 until state.seasons.lastIndex) { vm.selectSeason(state.seasons[at + 1]) }
        }
        val downloads by rememberDownloads(app, meta.id) { it.metaId == meta.id }
        val queued = remember(downloads) { downloads.associateBy { it.videoId } }
        val files by app.offlineFiles.collectAsStateWithLifecycle()
        val picking by app.picking.collectAsStateWithLifecycle()
        val online by app.online.collectAsStateWithLifecycle()
        // One moment for all rows: what is out does not change while the page is looked at.
        val now = remember(meta.id) { Clock.System.now() }
        val notOut = remember(state.episodes, now) { state.episodes.filter { it.notOutYet(meta.videos, now) }.mapTo(HashSet()) { it.id } }
        // The one to go on with is in sight.
        val list = remember(state.season) {
            val next = state.episodes.indexOfFirst { it.id == (chosen ?: last ?: state.primaryVideoId) }
            LazyListState((next - 1).coerceAtLeast(0))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().scrolls(list), state = list, contentPadding = PaddingValues(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 16.dp)) {
            items(state.episodes, key = { it.id }, contentType = { "episode" }) { video ->
                if (giveBack && video.id == last) LaunchedEffect(Unit) {
                    giveBack = false
                    if (byKeys) back.requestFocus()
                }
                val file = files[offlineKey(meta.id, video.id)]
                val item = queued[video.id]
                val target = { targetOf(meta, video) }
                val download = {
                    app.smartDownload(target().snapshot, meta.runtime) { reason ->
                        // The user picks one then, unless the streams of another are looked at.
                        val said = reason ?: "No streams were found."
                        if (streams.state.value.target == null) streams.open(target(), notice = said) else app.say("${episodeCode(video.season, video.episode) ?: video.title} was not downloaded. $said")
                    }
                }
                val play = { if (file != null) PlayerLauncher.play(offlineRequest(target(), file)) }
                EpisodeLine(
                    if (video.id == last) Modifier.focusRequester(back) else Modifier, video, now, video.id in notOut, meta.background ?: meta.poster, on = video.id == chosen,
                    arrow = arrowState(item.takeIf { file == null }, done = file != null, starting = offlineKey(meta.id, video.id) in picking),
                    canDownload = !state.fromDevice,
                    // Offline, a downloaded episode plays at once (its streams cannot be asked).
                    onClick = { if (file != null && (state.fromDevice || !online)) play() else streams.open(target()) },
                    onDownload = {
                        when (item?.state) {
                            null -> download()
                            DownloadState.FAILED -> app.retry(item.id)
                            DownloadState.PAUSED -> app.resume(item.id)
                            else -> onOpenDownloads()
                        }
                    },
                    menu = {
                        buildList {
                            if (file != null) add(MenuLine("Play download", Icons.Rounded.PlayArrow) { play() })
                            if (!state.fromDevice) {
                                add(MenuLine("Streams", Icons.AutoMirrored.Rounded.List) { streams.open(target()) })
                                if (file == null && item == null && video.id !in notOut) add(MenuLine("Download", Icons.Rounded.Download) { download() })
                                markChoices(vm.state.value.meta?.videos.orEmpty(), video, Clock.System.now()).forEach { choice ->
                                    if (video.id !in notOut || video.watched || choice.videos.size > 1) add(MenuLine(choice.label, if (choice.watched) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff) { vm.setWatched(choice.videos, choice.watched, app::say) })
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EpisodeLine(
    modifier: Modifier, video: Video, now: Instant, notOut: Boolean, showPicture: String?, on: Boolean, arrow: ArrowState, canDownload: Boolean, onClick: () -> Unit, onDownload: () -> Unit, menu: () -> List<MenuLine>,
) {
    Row(
        modifier.fillMaxWidth().pressWithMenu(menu, onClick = onClick).background(if (on) Palette.SlateHigh else Color.Transparent).padding(start = 8.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(video.episode?.toString().orEmpty(), style = DeskText.Figures, color = Palette.TextFaint, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.widthIn(min = 22.dp))
        Box(Modifier.width(108.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(5.dp))) {
            EpisodeArtwork(video.thumbnail, showPicture, video.title, Modifier.fillMaxSize(), showTitle = false)
            // Full: it was watched.
            if (video.watched || video.progress > 0f) ThinProgress(if (video.watched) 1f else video.progress, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f)) {
            Text(video.title, style = DeskText.Body, color = if (notOut) Palette.TextDim else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val day = remember(video.released, now) { releasedAt(video.released)?.let { (if (it > now) "Out " else "") + releaseDay(it, now, DeviceOffset) } } ?: if (notOut) "Not out yet" else null
            if (arrow is ArrowState.Failed) Text("Download failed", style = DeskText.Small, color = Palette.Rose)
            else if (day != null) Text(day, style = DeskText.Small, color = Palette.TextFaint, maxLines = 1)
        }
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (arrow is ArrowState.Done || (canDownload && (!notOut || arrow !is ArrowState.Idle))) DeskArrow(arrow, "Download ${video.title}", enabled = true, onClick = onDownload)
        }
    }
}
