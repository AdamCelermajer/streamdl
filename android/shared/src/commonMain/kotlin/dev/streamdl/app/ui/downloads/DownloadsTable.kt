package dev.streamdl.app.ui.downloads

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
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
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.formatSpan
import dev.streamdl.app.ui.common.formatSpeed
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskLight
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Raised
import dev.streamdl.app.ui.desk.SideWidth
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.episodes.DeviceOffset
import dev.streamdl.app.ui.episodes.dayLabel
import dev.streamdl.app.ui.episodes.localDay
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.ExpandMore
import dev.streamdl.app.ui.icons.FolderOpen
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlin.time.Instant

// Downloads on a computer: a table.

/** Beside the lines; what is in them starts 10 dp further in, below the page's name. */
private val TableSide = PageSide - 10.dp
private val Cell = 10.dp

@Composable
internal fun DownloadsTable(app: AppViewModel, onBrowse: () -> Unit, onOpenTitle: (kind: String, metaId: String) -> Unit) {
    // (The list itself changes twice a second: only the cells that show how far it is look at it.)
    val now = app.downloads.collectAsStateWithLifecycle()
    val running by remember { derivedStateOf { runningLines(now.value) } }
    val library by app.offline.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    LifecycleStartEffect(app) {
        app.refreshLibrary()
        onStopOrDispose { }
    }
    var open by rememberSaveable { mutableStateOf(listOf<String>()) }
    val ready = remember(library, open) { library?.let { readyLines(it, open) }.orEmpty() }

    val does = remember(app) { TableActions(app) }
    does.lines = running + ready
    does.openTitle = onOpenTitle
    does.openSeries = { id -> open = if (id in open) open - id else open + id }
    EscapeClears(does.selection)

    val room = windowDp().width.dp - SideWidth - TableSide * 2
    val scale = LocalDensity.current.fontScale
    val columns = remember(room, scale) { columnsFor(room, scale) }

    Column(Modifier.fillMaxSize()) {
        Head(app, running, narrow = room < 560.dp)
        if (library == null) {
            LoadingBox()
            return@Column
        }
        Storage(app, online, narrow = room < 560.dp)
        if (running.isEmpty() && ready.isEmpty()) {
            Nothing(if (online) onBrowse else null)
            return@Column
        }
        Names(columns, running.isNotEmpty())
        val list = rememberLazyListState()
        LaunchedEffect(Unit) {
            app.tabReselected.collect { if (it == Routes.DOWNLOADS) list.animateScrollToItem(0) }
        }
        val today = remember(library) { localDay(Clock.System.now(), DeviceOffset) }
        LazyColumn(Modifier.fillMaxSize().keysOfSelection(does).scrolls(list), state = list, contentPadding = PaddingValues(start = TableSide, end = TableSide, bottom = 24.dp)) {
            items(running, key = { "q:${it.id}" }, contentType = { "running" }) { RunningRow(it, now, columns, does) }
            if (ready.isNotEmpty()) item(key = "ready", contentType = "label") {
                Text("Ready to watch", style = DeskText.Strong, color = Palette.Text, modifier = Modifier.padding(start = Cell, top = 16.dp, bottom = 8.dp))
            }
            items(ready, key = { "r:${it.id}" }, contentType = { it::class }) { line ->
                when (line) {
                    is Line.Film -> FilmRow(line, columns, today, does)
                    is Line.Series -> SeriesRow(line, columns, today, does)
                    is Line.Episode -> EpisodeRow(line, columns, today, does)
                    is Line.Running -> Unit
                }
            }
        }
    }
    does.menu?.let { key(it) { RowMenuPopup(it) } }
    ConfirmDelete(does.question) { does.question = null }
    app.Move()
}

/** The key that goes back first takes the selection away. */
@Composable
private fun EscapeClears(selection: Selection) {
    val desk = LocalDesk.current ?: return
    if (selection.ids.isNotEmpty()) desk.OnBack { selection.clear() }
}

/** The keys that are for all that is selected. A click leaves the focus where it was: the table takes it then, or they would go to another line, or nowhere. */
@Composable
private fun Modifier.keysOfSelection(does: TableActions): Modifier {
    val input = LocalInputModeManager.current
    return onPreviewKeyEvent(does::keyForAll).focusRequester(does.focus).focusProperties { canFocus = input.inputMode == InputMode.Touch }.focusTarget()
}

/** Asks about videos in another folder. */
@Composable
private fun AppViewModel.Move() {
    val stats by storage.collectAsStateWithLifecycle()
    Platform.current.downloadFolder?.let { MoveQuestion(this, it, stats) }
}

/** What the lines do, and what is selected. */
@Stable
private class TableActions(private val app: AppViewModel) {
    var lines: List<Line> = emptyList()
    var openTitle: (kind: String, metaId: String) -> Unit = { _, _ -> }
    var openSeries: (metaId: String) -> Unit = {}

    val selection = Selection()
    val focus = FocusRequester()
    var question by mutableStateOf<PendingDelete?>(null)
    var menu by mutableStateOf<RowMenu?>(null)
        private set

    /** A click, or Enter. */
    fun click(line: Line, toggle: Boolean, extend: Boolean) {
        focus.requestFocus()
        when {
            extend -> selection.extend(line.id, lines)
            toggle -> selection.toggle(line.id)
            else -> {
                selection.start(line.id)
                when (line) {
                    is Line.Running -> details(line)
                    is Line.Film -> PlayerLauncher.play(line.movie.playRequest())
                    is Line.Series -> openSeries(line.show.metaId)
                    is Line.Episode -> PlayerLauncher.play(line.episode.playRequest(line.show))
                }
            }
        }
    }

    /** True: the key was for what is selected, wherever the focus is. */
    fun keyForAll(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        when {
            event.removes && selection.ids.isNotEmpty() -> remove(lines.filter { it.id in selection.ids })
            (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.A -> selection.all(lines)
            else -> return false
        }
        return true
    }

    private val KeyEvent.removes: Boolean get() = key == Key.Delete || (isMetaPressed && key == Key.Backspace)

    /** True: the key was for the line. */
    fun key(event: KeyEvent, line: Line, below: () -> Offset): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        when {
            event.removes -> remove(listOf(line))
            (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.Spacebar -> selection.toggle(line.id)
            event.isShiftPressed && event.key == Key.F10 -> showMenu(line, below())
            else -> return false
        }
        return true
    }

    /** All that are selected, if [line] is one of them. */
    private fun meant(line: Line): List<Line> = if (line.id in selection.ids) lines.filter { it.id in selection.ids } else listOf(line)

    fun showMenu(line: Line, at: Offset) {
        val meant = meant(line)
        if (meant.size == 1) selection.clear()
        val actions = if (meant.size > 1) actionsFor(meant) else actionsFor(line)
        menu = RowMenu(mutableStateOf(false), actions).also { it.open(at) }
    }

    private fun actionsFor(line: Line): List<RowAction> = when (line) {
        is Line.Running -> listOfNotNull(
            when {
                line.active -> RowAction("Pause") { app.pause(line.id) }
                line.state == DownloadState.PAUSED -> RowAction("Resume") { app.resume(line.id) }
                line.state == DownloadState.FAILED -> RowAction("Retry") { app.retry(line.id) }
                else -> null
            },
            if (line.state == DownloadState.FAILED) RowAction("Choose another stream") { otherStream(line) } else null,
            RowAction("Open details") { details(line) },
            RowAction(line.removeName, danger = true) { remove(listOf(line)) },
        )
        is Line.Film -> listOf(RowAction("Play") { PlayerLauncher.play(line.movie.playRequest()) }, RowAction("Open details") { details(line) }) + files(line) { line.movie.playRequest() }
        // (Its folder is that of its first episode.)
        is Line.Series -> listOf(RowAction("Open details") { details(line) }) + files(line) { line.show.episodes.first().playRequest(line.show) }
        is Line.Episode -> listOf(RowAction("Play") { PlayerLauncher.play(line.episode.playRequest(line.show)) }, RowAction("Open details") { details(line) }) +
            files(line) { line.episode.playRequest(line.show) }
    }

    private fun files(line: Line, request: () -> PlayRequest) = fileActions(app, { remove(listOf(line)) }, request)

    private fun actionsFor(many: List<Line>): List<RowAction> {
        val running = many.filterIsInstance<Line.Running>()
        fun each(name: String, wanted: (Line.Running) -> Boolean, run: (String) -> Unit): RowAction? =
            running.filter(wanted).takeIf { it.isNotEmpty() }?.let { these -> RowAction(name) { these.forEach { run(it.id) } } }
        return listOfNotNull(
            each("Pause", { it.active }, app::pause),
            each("Resume", { it.state == DownloadState.PAUSED }, app::resume),
            each("Retry", { it.state == DownloadState.FAILED }, app::retry),
            RowAction(Removal(many).label, danger = true) { remove(many) },
        )
    }

    fun toggle(line: Line.Running) = when {
        line.active -> app.pause(line.id)
        line.state == DownloadState.FAILED -> app.retry(line.id)
        else -> app.resume(line.id)
    }

    fun details(line: Line) = when (line) {
        is Line.Running -> openKnown(line.kind, line.metaId, line.title, line.poster)
        is Line.Film -> line.movie.let { openKnown(it.kind, it.metaId, it.name, it.posterPath, it.year, it.description) }
        is Line.Series -> openShow(line.show)
        is Line.Episode -> openShow(line.show)
    }

    private fun openShow(show: OfflineShow) = openKnown(show.kind, show.metaId, show.name, show.posterPath, show.year, show.description)

    private fun openKnown(kind: String, metaId: String, name: String, poster: String?, year: Int? = null, description: String? = null) {
        TitleCache.tapped(kind, metaId, name, poster, year, description)
        openTitle(kind, metaId)
    }

    /** The title's page opens with the streams of this video. */
    fun otherStream(line: Line.Running) {
        PlayerLauncher.requestOtherStreams(PlayRequest(url = "", title = line.title, subtitle = line.subtitle, kind = line.kind, metaId = line.metaId, videoId = line.videoId))
        details(line)
    }

    /** Asks first. */
    fun remove(lines: List<Line>) {
        question = when (val line = lines.singleOrNull()) {
            is Line.Running -> PendingDelete("Cancel this download?", listOf(line.title, line.subtitle).filter { it.isNotBlank() }.joinToString(" "), confirm = "Cancel download") { app.cancel(line.id) }
            is Line.Film -> PendingDelete("Delete ${line.movie.name}?", formatBytes(line.movie.sizeBytes)) { app.deleteOffline(listOf(line.movie.downloadId)) }
            is Line.Series -> PendingDelete("Delete ${line.show.name}?", "${episodesText(line.show)}, ${formatBytes(line.show.sizeBytes)}") { app.deleteTitle(line.show.metaId) }
            is Line.Episode -> line.episode.let { PendingDelete("Delete this episode?", "${episodeCode(it.season, it.episode)} - ${it.title}, ${formatBytes(it.sizeBytes)}") { app.deleteOffline(listOf(it.downloadId)) } }
            null -> Removal(lines).let { all ->
                PendingDelete("${all.label}?", if (all.videos.isEmpty()) names(lines) else formatBytes(all.bytes), confirm = if (all.videos.isEmpty()) "Cancel downloads" else "Delete") {
                    all.downloads.forEach(app::cancel)
                    if (all.videos.isNotEmpty()) app.deleteOffline(all.videos)
                    selection.clear()
                }
            }
        }
    }
}

/** The first few, each on its line. */
private fun names(lines: List<Line>): String {
    val all = lines.filterIsInstance<Line.Running>().map { line -> listOf(line.title, line.subtitle).filter { it.isNotBlank() }.joinToString(" ") }
    return (all.take(5) + if (all.size > 5) listOf("and ${all.size - 5} more") else emptyList()).joinToString("\n")
}

private val Line.Running.removeName: String get() = if (state == DownloadState.FAILED) "Remove download" else "Cancel download"

private fun episodesText(show: OfflineShow) = "${show.episodeCount} ${if (show.episodeCount == 1) "episode" else "episodes"}"

// Above the table

@Composable
private fun Head(app: AppViewModel, running: List<Line.Running>, narrow: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 6.dp).heightIn(min = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Downloads", style = DeskText.Page, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (running.isNotEmpty()) {
            val any = running.any { it.active }
            val failed = !any && running.all { it.state == DownloadState.FAILED }
            HeadButton(if (any) "Pause all" else if (failed) "Retry all" else "Resume all", if (any) Icons.Rounded.Pause else if (failed) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow, narrow) {
                if (any) app.pauseAll() else app.resumeAll()
            }
        }
        val folder = Platform.current.downloadFolder?.now?.collectAsStateWithLifecycle()?.value
        if (folder?.canOpen == true) HeadButton("Open folder", Icons.Rounded.FolderOpen, narrow) { app.changeFolder { it.open() } }
    }
}

@Composable
private fun HeadButton(text: String, icon: ImageVector, narrow: Boolean, onClick: () -> Unit) =
    if (narrow) SquareButton(icon, text, size = 36.dp, back = Raised, onClick = onClick) else DeskButton(text, icon = icon, onClick = onClick)

/** How full the drive is, and videos on their way to another folder. */
@Composable
private fun Storage(app: AppViewModel, online: Boolean, narrow: Boolean) {
    val known by app.storage.collectAsStateWithLifecycle()
    val stats = known ?: return
    val text: @Composable () -> Unit = {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = Palette.Text, fontWeight = FontWeight.SemiBold)) { append(formatBytes(stats.downloadsBytes)) }
                append(" used here, ${formatBytes(stats.freeBytes)} free")
                if (!online) withStyle(SpanStyle(color = Palette.Rose)) { append("   Offline") }
            },
            style = DeskText.Under.copy(fontFeatureSettings = "tnum"), color = Palette.TextDim,
        )
    }
    val around = Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 14.dp, bottom = 4.dp)
    if (narrow) Column(around, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SpaceBar(stats, Modifier.fillMaxWidth())
        text()
    } else Row(around, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        SpaceBar(stats, Modifier.weight(1f))
        text()
    }
    if (stats.moving) Row(
        Modifier.padding(horizontal = PageSide, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallWait()
        Text("Moving ${videos(stats.elsewhere)}", style = DeskText.Body, color = Palette.TextDim)
        DeskButton("Stop") { app.stopMoving() }
    }
}

/** The app's part, then that of everything else. Nothing is drawn when the drive's size is not known. */
@Composable
private fun SpaceBar(stats: StorageStats, modifier: Modifier) = Box(
    modifier.height(5.dp).drawBehind {
        val total = stats.totalBytes.toFloat()
        if (total <= 0f) return@drawBehind
        // A small download is still seen.
        val own = (stats.downloadsBytes / total).coerceIn(if (stats.downloadsBytes > 0) 0.01f else 0f, 1f)
        val used = ((stats.totalBytes - stats.freeBytes) / total).coerceIn(own, 1f)
        val round = CornerRadius(size.height / 2)
        drawRoundRect(Palette.Line, cornerRadius = round)
        drawRoundRect(OtherSpace, size = Size(size.width * used, size.height), cornerRadius = round)
        drawRoundRect(Palette.Amber, size = Size(size.width * own, size.height), cornerRadius = round)
    },
)

private val OtherSpace = Color(0xFF5C5248)

@Composable
private fun Nothing(onBrowse: (() -> Unit)?) = Column(
    Modifier.fillMaxSize().padding(bottom = 80.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
) {
    Icon(Icons.Rounded.Download, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(40.dp))
    Text("No downloads yet", style = DeskText.Head, color = Palette.Text)
    if (onBrowse != null) DeskButton("Browse", main = true, onClick = onBrowse)
}

/** The names of the columns. */
@Composable
private fun Names(columns: Columns, running: Boolean) {
    if (columns.size == 0.dp) return
    Row(
        Modifier.padding(horizontal = TableSide).fillMaxWidth().heightIn(min = 32.dp).drawBehind { drawRect(Palette.Line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val name: @Composable (String, Modifier, TextAlign) -> Unit = { text, modifier, align ->
            Text(text, style = DeskText.Under, color = Palette.TextFaint, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.padding(horizontal = Cell))
        }
        name("Title", Modifier.weight(1f), TextAlign.Start)
        name(if (running) "Progress" else "", Modifier.width(columns.progress), TextAlign.Start)
        if (columns.speed > 0.dp) name(if (running) "Speed" else "", Modifier.width(columns.speed), TextAlign.End)
        if (columns.left > 0.dp) name(if (running) "Time left" else "", Modifier.width(columns.left), TextAlign.End)
        name("Size", Modifier.width(columns.size), TextAlign.End)
        Box(Modifier.width(columns.actions))
    }
}

// The lines

/** Where something is, asked only when it is needed. */
private class Spot {
    var at: LayoutCoordinates? = null
    fun below(): Offset = at?.takeIf { it.isAttached }?.let { it.positionInWindow() + Offset(0f, it.size.height.toFloat()) } ?: Offset.Zero
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LineRow(line: Line, does: TableActions, label: String, content: @Composable RowScope.(menu: @Composable () -> Unit) -> Unit) {
    val current by rememberUpdatedState(line)
    val window = LocalWindowInfo.current
    val picked by remember(does, line.id) { derivedStateOf { line.id in does.selection.ids } }
    val row = remember { Spot() }
    Row(
        Modifier.fillMaxWidth().onPlaced { row.at = it }.clip(RoundedCornerShape(7.dp)).background(if (picked) Raised else Color.Transparent)
            .onPreviewKeyEvent { does.key(it, current, row::below) }
            .combinedClickable(interactionSource = null, indication = DeskLight(7.dp), onClickLabel = label) {
                val keys = window.keyboardModifiers
                does.click(current, toggle = keys.isCtrlPressed || keys.isMetaPressed, extend = keys.isShiftPressed)
            }
            .rightClick { does.showMenu(current, it) }
            .semantics { selected = picked }
            .heightIn(min = 58.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content {
            val button = remember { Spot() }
            SquareButton(Icons.Rounded.MoreVert, "More", Modifier.onPlaced { button.at = it }, iconSize = 20.dp, tint = Palette.TextDim) { does.showMenu(current, button.below()) }
        }
    }
}

@Composable
private fun RunningRow(line: Line.Running, now: State<List<DownloadItem>>, columns: Columns, does: TableActions) = LineRow(line, does, "Open ${line.title}") {
    val item = remember(line.id) { derivedStateOf { now.value.firstOrNull { it.id == line.id } } }
    val narrow = columns.size == 0.dp
    val failed = line.state == DownloadState.FAILED
    val far: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // One that failed before anything arrived has no bar.
            if (!failed || remember(item) { derivedStateOf { (item.value?.downloadedBytes ?: 0) > 0 } }.value) Progress(item, line.active, if (failed && !narrow) Modifier.width(columns.progress - Cell * 2) else Modifier)
            if (failed) Why(line, does)
            else if (columns.speed == 0.dp && line.state != DownloadState.DOWNLOADING) Text(waitText(line.state, line.note), style = DeskText.Small, color = Palette.TextDim)
        }
    }
    Title(line.poster, line.title, line.subtitle, Modifier.weight(1f)) { if (narrow) far(Modifier.padding(top = 4.dp)) }
    when {
        narrow -> Unit
        // What went wrong is said in full.
        failed -> far(Modifier.width(columns.progress + columns.speed + columns.left).padding(horizontal = Cell, vertical = 8.dp))
        else -> {
            far(Modifier.width(columns.progress).padding(horizontal = Cell))
            if (columns.speed > 0.dp && line.state != DownloadState.DOWNLOADING) {
                Text(
                    waitText(line.state, line.note), style = DeskText.Body, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(columns.speed + columns.left).padding(horizontal = Cell),
                )
            } else {
                if (columns.speed > 0.dp) Figure(columns.speed) { item.value?.let { formatSpeed(it.speedBps) } }
                if (columns.left > 0.dp) Figure(columns.left) { item.value?.etaSecs?.let(::formatSpan) }
            }
        }
    }
    if (!narrow) Figure(columns.size) { item.value?.let { formatBytes(it.totalBytes?.takeIf { all -> all > 0 } ?: it.downloadedBytes) } }
    Actions(columns) {
        when (line.state) {
            DownloadState.PAUSED -> SquareButton(Icons.Rounded.PlayArrow, "Resume", iconSize = 22.dp, tint = Palette.TextDim) { does.toggle(line) }
            DownloadState.FAILED -> SquareButton(Icons.Rounded.Refresh, "Retry", iconSize = 20.dp, tint = Palette.TextDim) { does.toggle(line) }
            DownloadState.COMPLETED -> Unit
            else -> SquareButton(Icons.Rounded.Pause, "Pause", iconSize = 20.dp, tint = Palette.TextDim) { does.toggle(line) }
        }
        SquareButton(Icons.Rounded.Close, line.removeName, iconSize = 20.dp, tint = Palette.TextDim) { does.remove(listOf(line)) }
    }
}

/** The bar and the percentage. The bar is only drawn again when it moves. */
@Composable
private fun Progress(item: State<DownloadItem?>, active: Boolean, modifier: Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(Cell), verticalAlignment = Alignment.CenterVertically) {
    Box(
        Modifier.weight(1f).height(4.dp).drawBehind {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(Palette.Line, cornerRadius = round)
            val part = (item.value?.progress ?: 0f).coerceIn(0f, 1f)
            if (part > 0f) drawRoundRect(if (active) Palette.Amber else Palette.TextFaint, size = Size((size.width * part).coerceAtLeast(size.height), size.height), cornerRadius = round)
        },
    )
    val percent by remember(item) { derivedStateOf { item.value?.takeIf { (it.totalBytes ?: 0) > 0 }?.let { "${(it.progress.coerceIn(0f, 1f) * 100).toInt()}%" }.orEmpty() } }
    Text(percent, style = DeskText.Figures, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.width(38.dp * LocalDensity.current.fontScale))
}

@Composable
private fun Why(line: Line.Running, does: TableActions) {
    Text(line.note ?: "The download failed.", style = DeskText.Under, color = Palette.Rose)
    Text("Choose another stream", style = DeskText.Under, color = Palette.Amber, modifier = Modifier.press(4.dp) { does.otherStream(line) }.padding(vertical = 2.dp))
}

/** A cell with a figure: composed again only when what it says is different. */
@Composable
private fun Figure(width: Dp, text: () -> String?) {
    val now by rememberUpdatedState(text)
    val shown by remember { derivedStateOf { now().orEmpty() } }
    Text(shown, style = DeskText.Figures, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.width(width).padding(horizontal = Cell))
}

@Composable
private fun Actions(columns: Columns, content: @Composable () -> Unit) =
    Row(Modifier.width(columns.actions).padding(horizontal = Cell), horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End)) { content() }

/** [under]: the file, or which video of the title it is. */
@Composable
private fun Title(poster: String?, name: String, under: String, modifier: Modifier, below: @Composable () -> Unit = {}) =
    Row(modifier.padding(horizontal = Cell, vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(poster, name, Modifier.size(29.dp, 43.dp).clip(RoundedCornerShape(3.dp)), showTitle = false)
        Names(name, under, below)
    }

@Composable
private fun Names(name: String, under: String, below: @Composable () -> Unit = {}) = Column {
    Text(name, style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (under.isNotEmpty()) Text(under, style = DeskText.Small, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    below()
}

/** What stands in place of the progress once a video is there: how much of it is left, or since when it is here. */
private fun stateText(watched: Boolean, positionMs: Long, durationMs: Long, completedAt: Long, today: Long): String = when {
    watched -> "Watched"
    positionMs > 0 && durationMs > positionMs -> formatEta((durationMs - positionMs) / 1000)
    completedAt > 0 -> dayLabel(localDay(Instant.fromEpochSeconds(completedAt), DeviceOffset), today)
    else -> ""
}

private fun fileName(path: String): String = path.substringAfterLast('/').substringAfterLast('\\')

/** The cells after the title of a video that is there. */
@Composable
private fun ReadyCells(columns: Columns, state: String, bytes: Long) {
    if (columns.size == 0.dp) return
    Text(state, style = DeskText.Figures, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(columns.progress + columns.speed + columns.left).padding(horizontal = Cell))
    Text(formatBytes(bytes), style = DeskText.Figures, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.width(columns.size).padding(horizontal = Cell))
}

/** The same below the title, where there are no columns. */
@Composable
private fun ReadyBelow(columns: Columns, state: String, bytes: Long) {
    if (columns.size == 0.dp) Text("${formatBytes(bytes)}   $state", style = DeskText.Small, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun FilmRow(line: Line.Film, columns: Columns, today: Long, does: TableActions) = LineRow(line, does, "Play") { menu ->
    val movie: OfflineMovie = line.movie
    val state = stateText(movie.watched, movie.positionMs, movie.durationMs, movie.completedAt, today)
    Title(movie.posterPath, movie.name, fileName(movie.filePath), Modifier.weight(1f)) { ReadyBelow(columns, state, movie.sizeBytes) }
    ReadyCells(columns, state, movie.sizeBytes)
    Actions(columns) {
        SquareButton(Icons.Rounded.PlayArrow, "Play", iconSize = 22.dp, tint = Palette.TextDim) { does.click(line, toggle = false, extend = false) }
        menu()
    }
}

@Composable
private fun SeriesRow(line: Line.Series, columns: Columns, today: Long, does: TableActions) = LineRow(line, does, if (line.open) "Hide the episodes" else "Show the episodes") { menu ->
    val show = line.show
    val state = remember(show, today) { stateText(show.episodes.all { it.watched }, 0, 0, show.episodes.maxOfOrNull { it.completedAt } ?: 0, today) }
    Title(show.posterPath, show.name, episodesText(show), Modifier.weight(1f)) { ReadyBelow(columns, state, show.sizeBytes) }
    ReadyCells(columns, state, show.sizeBytes)
    Actions(columns) {
        // (A click anywhere on the line does it.)
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(22.dp).then(if (line.open) Modifier.rotate(180f) else Modifier))
        }
        menu()
    }
}

@Composable
private fun EpisodeRow(line: Line.Episode, columns: Columns, today: Long, does: TableActions) = LineRow(line, does, "Play") { menu ->
    val episode: OfflineEpisode = line.episode
    val state = stateText(episode.watched, episode.positionMs, episode.durationMs, episode.completedAt, today)
    // Below the series' name.
    Box(Modifier.weight(1f).padding(start = Cell + 41.dp, end = Cell, top = 7.dp, bottom = 7.dp)) {
        Names("${episodeCode(episode.season, episode.episode)}  ${episode.title}", fileName(episode.filePath)) { ReadyBelow(columns, state, episode.sizeBytes) }
    }
    ReadyCells(columns, state, episode.sizeBytes)
    Actions(columns) {
        SquareButton(Icons.Rounded.PlayArrow, "Play", iconSize = 22.dp, tint = Palette.TextDim) { does.click(line, toggle = false, extend = false) }
        menu()
    }
}
