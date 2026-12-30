package dev.streamdl.app.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineShow
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.AlertDialog
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.RoundProgress
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuButton
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.clickableWithMenu
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.formatSpeed
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.desk.ListWidth
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.Question
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.sideRoom
import dev.streamdl.app.ui.icons.CheckCircle
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.DeleteOutline
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.FolderOpen
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.KeyboardArrowRight
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.episodeWords
import kotlin.coroutines.resume
import kotlinx.coroutines.cancel

/** What a confirmation dialog is about to delete. */
internal class PendingDelete(val title: String, val text: String, val confirm: String = "Delete", val run: () -> Unit)

@Composable
internal fun ConfirmDelete(pending: PendingDelete?, onDone: () -> Unit) {
    if (pending == null) return
    Question(pending.title, pending.text, yes = pending.confirm, no = "Keep", danger = true, onClose = onDone, run = pending.run)
}

@Composable
fun DownloadsScreen(
    app: AppViewModel,
    onOpenShow: (metaId: String) -> Unit,
    onBrowse: () -> Unit,
    /** The title's page. "Choose another stream" on a failed download opens it with the streams of that video. */
    onOpenTitle: (kind: String, metaId: String) -> Unit,
) {
    if (LocalDesk.current != null) {
        DeskDownloads(app, onOpenTitle)
        return
    }
    val downloads by app.downloads.collectAsStateWithLifecycle()
    val offline by app.offline.collectAsStateWithLifecycle()
    val storage by app.storage.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingDelete?>(null) }

    val library = offline
    val shows = library?.shows.orEmpty()
    val movies = library?.movies.orEmpty()
    val hasOffline = shows.isNotEmpty() || movies.isNotEmpty()
    LaunchedEffect(hasOffline) { if (!hasOffline) editing = false }
    LifecycleStartEffect(app) {
        app.refreshLibrary()
        onStopOrDispose { }
    }
    val heldBack by Platform.current.stoppedInBackground.collectAsStateWithLifecycle()
    val folder = Platform.current.downloadFolder
    val folderNow = folder?.now?.collectAsStateWithLifecycle()?.value

    val otherStream = { item: DownloadItem ->
        // The page opens the streams sheet of this video (as "Other streams" in the player does).
        PlayerLauncher.requestOtherStreams(PlayRequest(url = "", title = item.title, subtitle = item.subtitle, kind = item.kind, metaId = item.metaId, videoId = item.videoId))
        onOpenTitle(item.kind, item.metaId)
    }
    // The X sits next to Pause: a slip must not throw away gigabytes.
    val cancel = { item: DownloadItem -> app.askCancel(item) }
    val cancelAll = { line: Line.Waiting ->
        pending = PendingDelete("Cancel ${line.items.size} downloads?", line.which, "Cancel them") { line.items.forEach { app.cancel(it.id) } }
    }
    val deleteShow = { show: OfflineShow ->
        pending = PendingDelete("Delete ${show.name}?", "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}, ${formatBytes(show.sizeBytes)}") { app.deleteTitle(show.metaId) }
    }
    val deleteMovie = { movie: OfflineMovie ->
        pending = PendingDelete("Delete ${movie.name}?", formatBytes(movie.sizeBytes)) { app.deleteOffline(listOf(movie.downloadId)) }
    }
    if (onTv) when {
        library == null -> LoadingBox()
        !hasOffline && downloads.isEmpty() -> MessageBox(House.download, "No downloads yet", detail = "Movies and episodes you download play without a connection.", actionLabel = if (online) "Browse" else null, onAction = if (online) onBrowse else null)
        else -> TvDownloads(app, downloads, shows, movies, storage, folderNow, onOpenShow, onOpenTitle, otherStream, cancel, cancelAll, deleteShow, deleteMovie) { delete, request -> fileActions(app, delete, request) }
    }
    else Column(Modifier.fillMaxSize()) {
        val list = rememberLazyListState()
        val side = sideRoom(ListWidth)
        ScreenHeader("Downloads", Modifier.padding(horizontal = side)) {
            if (hasOffline && !editing && folderNow?.canOpen == true) IconButton(onClick = { app.changeFolder { it.open() } }) { Icon(Icons.Rounded.FolderOpen, contentDescription = "Open folder", tint = Palette.TextDim) }
            if (hasOffline) TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit") }
        }
        if (library == null) {
            LoadingBox()
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(start = side, end = side, bottom = 24.dp)) {
            val stats = storage
            if (stats != null) {
                item(key = "storage", contentType = "storage") { StorageBar(stats, online) }
                if (stats.moving) item(key = "moving", contentType = "moving") { MoveRow(app, stats, Modifier.padding(start = PageSide, end = PageSide - 12.dp)) }
            }
            if (heldBack) {
                item(key = "background", contentType = "moving") {
                    Row(Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("The phone stopped downloads in the background", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.weight(1f))
                        TextButton(onClick = { Platform.current.allowBackground() }) { Text("Allow") }
                        IconButton(onClick = { Platform.current.dismissStoppedInBackground() }) { Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = shade(Palette.TextDim)) }
                    }
                }
            }
            if (folderNow?.hasOlder == true) {
                item(key = "older", contentType = "moving") {
                    Row(Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Downloads from before in ${folderNow.name}", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.weight(1f))
                        TextButton(onClick = { app.changeFolder { it.pick(older = true) } }) { Text("Add") }
                    }
                }
            }
            if (downloads.isNotEmpty()) {
                item(key = "downloading", contentType = "label") {
                    SectionLabel("Downloading") {
                        val anyRunning = downloads.any { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.PREPARING }
                        val onlyFailed = !anyRunning && downloads.all { it.state == DownloadState.FAILED }
                        TextButton(onClick = { if (anyRunning) app.pauseAll() else app.resumeAll() }) {
                            Text(if (anyRunning) "Pause all" else if (onlyFailed) "Retry all" else "Resume all")
                        }
                    }
                }
                items(downloads, key = { "q:${it.id}" }, contentType = { "download" }) { item ->
                    DownloadRow(
                        item, onOpen = { onOpenTitle(item.kind, item.metaId) }, onPause = { app.pause(item.id) }, onResume = { app.resume(item.id) }, onRetry = { app.retry(item.id) },
                        onOtherStream = { otherStream(item) },
                        onCancel = { cancel(item) },
                    )
                }
            }
            if (hasOffline) {
                item(key = "downloaded", contentType = "label") { SectionLabel("Downloaded") }
                items(shows, key = { "show:${it.metaId}" }, contentType = { "title" }) { show ->
                    TitleRow(
                        poster = show.posterPath,
                        name = show.name,
                        line = "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}  ·  ${formatBytes(show.sizeBytes)}",
                        editing = editing,
                        progress = null,
                        onClick = { onOpenShow(show.metaId) },
                        onDelete = { deleteShow(show) },
                        chevron = true,
                    )
                }
                items(movies, key = { "movie:${it.downloadId}" }, contentType = { "title" }) { movie ->
                    val delete = { deleteMovie(movie) }
                    TitleRow(
                        poster = movie.posterPath,
                        name = movie.name,
                        line = listOfNotNull(movie.year?.toString(), formatBytes(movie.sizeBytes), if (movie.watched) "Watched" else null).joinToString("  ·  "),
                        editing = editing,
                        progress = if (movie.durationMs > 0 && !movie.watched) movie.positionMs.toFloat() / movie.durationMs else null,
                        onClick = { PlayerLauncher.play(movie.playRequest()) },
                        menu = rememberRowMenu(listOf(RowAction("Open details") { onOpenTitle(movie.kind, movie.metaId) }) + fileActions(app, delete) { movie.playRequest() }),
                        onDelete = delete,
                        chevron = false,
                    )
                }
            }
            if (!hasOffline && downloads.isEmpty()) {
                item(key = "empty") {
                    MessageBox(
                        Icons.Rounded.Download, "No downloads yet",
                        actionLabel = if (online) "Browse" else null, onAction = if (online) onBrowse else null,
                        modifier = Modifier.fillParentMaxHeight(0.7f),
                    )
                }
            }
        }
    }
    ConfirmDelete(pending) { pending = null }
    folder?.let { MoveQuestion(app, it, storage) }
}

internal fun OfflineMovie.playRequest() = PlayRequest(
    url = filePath, title = name, subtitle = year?.toString(),
    kind = kind, metaId = metaId, videoId = videoId, poster = posterPath,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageBar(stats: StorageStats, online: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = PageSide, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The volume's size is not always known (0): then there are two figures and no bar.
        val known = stats.totalBytes > 0
        val otherBytes = (stats.totalBytes - stats.freeBytes - stats.downloadsBytes).coerceAtLeast(0)
        if (known) {
            val total = stats.totalBytes
            // A small download still gets a visible sliver.
            val app = (stats.downloadsBytes.toFloat() / total).coerceIn(0f, 1f).let { if (it > 0f) it.coerceAtLeast(0.01f) else 0f }
            val other = (otherBytes.toFloat() / total).coerceIn(0f, 1f - app)
            Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(FreeColor)) {
                if (app > 0f) Box(Modifier.weight(app).height(8.dp).background(Palette.Amber))
                if (other > 0f) Box(Modifier.weight(other).height(8.dp).background(OtherColor))
                val free = 1f - app - other
                if (free > 0f) Box(Modifier.weight(free).height(8.dp))
            }
        }
        // Wraps with large text: each figure stays whole on its line.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Legend(Palette.Amber, "StreamDL ${formatBytes(stats.downloadsBytes)}")
            if (known) Legend(OtherColor, "Other ${formatBytes(otherBytes)}")
            Legend(FreeColor, "Free ${formatBytes(stats.freeBytes)}", outlined = true)
            if (!online) Text("OFFLINE", style = Overline, color = Palette.Rose)
        }
    }
}

/** The storage bar's other apps and free space: grey tones that still read on the dark page. */
private val OtherColor = Color(0xFF8A8176)
private val FreeColor = Palette.Line

@Composable
private fun Legend(color: Color, text: String, outlined: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        val dot = Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(color)
        Box(if (outlined) dot.border(1.dp, Palette.TextFaint, RoundedCornerShape(50)) else dot)
        Text(text, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, maxLines = 1)
    }
}

@Composable
private fun DownloadRow(
    item: DownloadItem, onOpen: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit, onCancel: () -> Unit,
    onOtherStream: () -> Unit,
) {
    val failed = item.state == DownloadState.FAILED
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open ${item.title}", onClick = onOpen).padding(start = PageSide, end = PageSide - 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(item.poster, item.title, Modifier.width(54.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.extraSmall), showTitle = false)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) {
                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // A download that failed before anything was saved has no bar: a full red one
            // would read as "100 %".
            if (!failed || item.downloadedBytes > 0) {
                RoundProgress(
                    item.progress,
                    color = when (item.state) {
                        DownloadState.FAILED, DownloadState.PAUSED -> Palette.TextFaint
                        else -> Palette.Amber
                    },
                )
            }
            if (failed) {
                // The whole reason, never cut short: it says what to do next.
                Text(item.error ?: "The download failed.", style = MaterialTheme.typography.bodySmall, color = Palette.Rose)
                TextButton(onClick = onOtherStream, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                    Text("Choose another stream")
                }
            } else {
                // Two short lines (how far; how fast or why it waits), so no separator is ever
                // left hanging at the end of a wrapped line.
                downloadLines(item).forEach { parts -> StatusLine(parts) }
            }
        }
        when (item.state) {
            DownloadState.PAUSED -> IconButton(onClick = onResume) { Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume") }
            DownloadState.FAILED -> IconButton(onClick = onRetry) { Icon(Icons.Rounded.Refresh, contentDescription = "Retry") }
            DownloadState.COMPLETED -> Unit
            else -> IconButton(onClick = onPause) { Icon(Icons.Rounded.Pause, contentDescription = "Pause") }
        }
        IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, contentDescription = if (failed) "Remove download" else "Cancel download", tint = shade(Palette.TextDim)) }
    }
}

private const val SEP = "\u00A0\u00A0·\u00A0\u00A0"

/**
 * One line of a download's status, its parts joined by [SEP]. When they do not fit on one line
 * (the largest text sizes), each part takes a line of its own: nothing is cut short and no
 * separator is left at a line's end.
 */
@Composable
private fun StatusLine(parts: List<String>) {
    val style = MaterialTheme.typography.labelSmall
    Layout({
        parts.forEachIndexed { i, part ->
            if (i > 0) Text(SEP, style = style, color = Palette.TextFaint, maxLines = 1)
            Text(part, style = style, color = Palette.TextFaint)
        }
    }) { texts, constraints ->
        val width = texts.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val placed = texts.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        if (parts.size == 1 || width <= constraints.maxWidth) {
            layout(placed.sumOf { it.width }, placed.maxOf { it.height }) {
                var x = 0
                placed.forEach { it.placeRelative(x, 0); x += it.width }
            }
        } else {
            val lines = placed.filterIndexed { i, _ -> i % 2 == 0 }
            layout(lines.maxOf { it.width }, lines.sumOf { it.height }) {
                var y = 0
                lines.forEach { it.placeRelative(0, y); y += it.height }
            }
        }
    }
}

/**
 * The status of a download that has not failed, as up to two lines of parts: how far it is
 * ("128 MB of 1.5 GB", "8%"), then how fast and how long ("1.5 MB/s", "15 min left") or why it
 * waits ("Paused", "Waiting for a network connection").
 */
internal fun downloadLines(item: DownloadItem): List<List<String>> {
    val total = item.totalBytes?.takeIf { it > 0 }
    val percent = "${(item.progress.coerceIn(0f, 1f) * 100).toInt()}%"
    val sizes = when {
        total != null -> listOf("${formatBytes(item.downloadedBytes)}\u00A0of\u00A0${formatBytes(total)}", percent)
        item.downloadedBytes > 0 -> listOf(formatBytes(item.downloadedBytes))
        else -> null
    }
    val status = when (item.state) {
        // (Nothing comes: what it waits for.)
        DownloadState.DOWNLOADING -> item.error?.takeIf { item.speedBps <= 0 }?.let(::listOf) ?: listOfNotNull(formatSpeed(item.speedBps), item.etaSecs?.let(::formatEta))
        else -> listOf(waitText(item.state, item.error))
    }.filter { it.isNotBlank() }
    // A download that waits shows how far it got only when it got anywhere.
    val first = sizes.takeIf { item.downloadedBytes > 0 || item.state == DownloadState.DOWNLOADING }
    return listOfNotNull(first, status.takeIf { it.isNotEmpty() })
}

/** What a download that does not run now says of itself. [note]: what the core says, `DownloadItem.error`. */
internal fun waitText(state: DownloadState, note: String?): String = when (state) {
    DownloadState.DOWNLOADING -> ""
    DownloadState.QUEUED -> note ?: "Queued"
    DownloadState.PREPARING -> note ?: "Preparing"
    DownloadState.PAUSED -> "Paused"
    DownloadState.FAILED -> note ?: "Failed"
    DownloadState.COMPLETED -> "Finishing"
}

@Composable
private fun TitleRow(
    poster: String?, name: String, line: String, editing: Boolean, progress: Float?,
    onClick: () -> Unit, onDelete: () -> Unit, chevron: Boolean,
    menu: RowMenu? = null,
) {
    val actions = menu ?: rememberRowMenu(emptyList())
    Row(
        Modifier.fillMaxWidth().clickableWithMenu(actions, onClick = onClick).padding(start = PageSide, end = PageSide - 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(54.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.extraSmall)) {
            Artwork(poster, name, Modifier.fillMaxSize(), showTitle = false)
            if (progress != null && progress > 0f) ThinProgress(progress, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            editing -> IconButton(onClick = onDelete) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete $name", tint = shade(Palette.Rose)) }
            chevron -> Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.padding(end = 12.dp))
            else -> RowMenuButton(actions, name)
        }
    }
}

/** What can be done with a downloaded file. [delete] asks first. */
internal fun fileActions(app: AppViewModel, delete: () -> Unit, request: () -> PlayRequest): List<RowAction> = listOfNotNull(
    OtherPlayer.labelForFile()?.let { RowAction(it, icon = House.external) { app.openElsewhere(request()) } },
    if (onTv) null else RowAction(Platform.current.shareVideoLabel) { app.shareVideo(request()) },
    RowAction("Delete", danger = true, icon = House.trash, run = delete),
)

/** The downloaded episodes of one show, by season. Works offline. A tap on the show itself opens its page, with every episode. */
@Composable
fun OfflineShowScreen(app: AppViewModel, metaId: String, onBack: () -> Unit, onOpenTitle: (kind: String, metaId: String) -> Unit) {
    val offline by app.offline.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingDelete?>(null) }
    val library = offline
    val show = remember(library, metaId) { library?.shows?.firstOrNull { it.metaId == metaId } }

    // The last episode was deleted: nothing left to show (leave once).
    var left by remember { mutableStateOf(false) }
    LaunchedEffect(library, show) {
        if (library != null && show == null && !left) {
            left = true
            onBack()
        }
    }

    if (onTv) {
        if (show == null) LoadingBox()
        else TvOfflineShow(
            show, onOpen = { onOpenTitle(show.kind, show.metaId) },
            onDeleteAll = { pending = PendingDelete("Delete ${show.name}?", "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}, ${formatBytes(show.sizeBytes)}") { app.deleteTitle(show.metaId) } },
            onDelete = { episode -> pending = PendingDelete("Delete this episode?", "${episodeWords(episode.season, episode.episode)} ${episode.title}, ${formatBytes(episode.sizeBytes)}") { app.deleteOffline(listOf(episode.downloadId)) } },
        ) { delete, request -> fileActions(app, delete, request) }
    }
    else Column(Modifier.fillMaxSize()) {
        // The name is large at the top of the page: up here only when that has been scrolled away.
        val list = rememberLazyListState()
        val far = with(LocalDensity.current) { 40.dp.toPx() }
        val side = sideRoom(ListWidth)
        ScreenHeader(show?.name.orEmpty(), Modifier.padding(horizontal = side), onBack = onBack, titleAlpha = {
            if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / far - 1f).coerceIn(0f, 1f)
        }) {
            if (show != null) {
                TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit") }
            }
        }
        if (show == null) {
            LoadingBox()
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(start = side, end = side, bottom = 24.dp)) {
            item(key = "summary", contentType = "summary") { ShowSummary(show, onOpen = { onOpenTitle(show.kind, show.metaId) }) }
            if (editing) {
                item(key = "deleteAll", contentType = "deleteAll") {
                    TextButton(
                        onClick = {
                            pending = PendingDelete("Delete ${show.name}?", "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}, ${formatBytes(show.sizeBytes)}") {
                                app.deleteTitle(show.metaId)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) { Text("Delete all episodes", color = shade(Palette.Rose)) }
                }
            }
            show.seasons.forEach { season ->
                item(key = "season:${season.season}", contentType = "label") {
                    val size = season.episodes.sumOf { it.sizeBytes }
                    SectionLabel(if (season.season == 0) "Specials" else "Season ${season.season}") {
                        Text(formatBytes(size), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, modifier = Modifier.padding(end = 12.dp))
                    }
                }
                items(season.episodes, key = { "ep:${it.downloadId}" }, contentType = { "episode" }) { episode ->
                    val delete = {
                        pending = PendingDelete("Delete this episode?", "${episodeCode(episode.season, episode.episode)} - ${episode.title}, ${formatBytes(episode.sizeBytes)}") {
                            app.deleteOffline(listOf(episode.downloadId))
                        }
                    }
                    OfflineEpisodeRow(
                        episode = episode,
                        showPicture = show.posterPath,
                        editing = editing,
                        onClick = { PlayerLauncher.play(episode.playRequest(show)) },
                        menu = rememberRowMenu(fileActions(app, delete) { episode.playRequest(show) }),
                        onDelete = delete,
                    )
                }
            }
        }
    }
    ConfirmDelete(pending) { pending = null }
}

internal fun OfflineEpisode.playRequest(show: OfflineShow) = PlayRequest(
    url = filePath, title = show.name, subtitle = "${episodeCode(season, episode)} - $title",
    kind = show.kind, metaId = show.metaId, videoId = videoId, poster = show.posterPath,
    season = season, episode = episode,
)

@Composable
private fun ShowSummary(show: OfflineShow, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "All episodes", onClick = onOpen).padding(start = PageSide, end = PageSide - 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(show.posterPath, show.name, Modifier.width(92.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.small), showTitle = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(listOfNotNull(show.name, show.year?.let { "($it)" }).joinToString(" "), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}  ·  ${formatBytes(show.sizeBytes)}",
                style = MaterialTheme.typography.labelSmall, color = Palette.TextDim,
            )
            val description = show.description
            if (!description.isNullOrBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Palette.TextFaint)
    }
}

@Composable
private fun OfflineEpisodeRow(episode: OfflineEpisode, showPicture: String?, editing: Boolean, onClick: () -> Unit, menu: RowMenu, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickableWithMenu(menu, onClick = onClick).padding(start = PageSide, end = PageSide - 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.extraSmall)) {
            EpisodeArtwork(episode.thumbnailPath, showPicture, episode.episode.toString(), Modifier.fillMaxSize(), number = episode.episode.toString())
            if (episode.watched) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = Palette.Amber, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp))
            } else if (episode.durationMs > 0 && episode.positionMs > 0) {
                ThinProgress(episode.positionMs.toFloat() / episode.durationMs, Modifier.align(Alignment.BottomCenter))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("${episode.episode}. ${episode.title}", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formatBytes(episode.sizeBytes), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        }
        if (editing) {
            IconButton(onClick = onDelete) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete episode ${episode.episode}, ${episode.title}", tint = shade(Palette.Rose)) }
        } else {
            RowMenuButton(menu, "episode ${episode.episode}, ${episode.title}")
        }
    }
}
