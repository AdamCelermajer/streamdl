package dev.streamdl.app.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.OfflineShow
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.Routes
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.KeptFocus
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.LocalPageMenu
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageMenu
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideWidth
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.TimeLine
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.forgetsFocus
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.keepsFocus
import dev.streamdl.app.ui.desk.menuKey
import dev.streamdl.app.ui.desk.reaches
import dev.streamdl.app.ui.desk.rememberKeptFocus
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.settings.PageHead
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Downloads on a computer: what is on its way in two columns, and below it what can be watched, as posters.

private val PosterLeast = 190.dp
private val PosterGap = 20.dp
private val LineGap = 28.dp
private val ColumnGap = 56.dp

/** The icons of a line's buttons, not the buttons themselves, end where the line does. */
private val ButtonOver = 9.dp

@Composable
internal fun DeskDownloads(app: AppViewModel, onOpenTitle: (kind: String, metaId: String) -> Unit) {
    // (The list itself changes twice a second: only what shows how far one is looks at it.)
    val now = app.downloads.collectAsStateWithLifecycle()
    val loading by remember { derivedStateOf { loadingLines(now.value) } }
    val library by app.offline.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    LifecycleStartEffect(app) {
        app.refreshLibrary()
        onStopOrDispose { }
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val ready = remember(library, open) { library?.let { readyLines(it, open) }.orEmpty() }

    val menu = LocalPageMenu.current
    val kept = rememberKeptFocus()
    val does = remember(app) { DownloadActions(app, menu, kept) }
    does.lines = loading + ready
    does.openTitle = onOpenTitle
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    does.openSeries = { id ->
        open = id.takeIf { it != open }
        if (open != null) scope.launch { grid.showEpisodes() }
    }
    EscapeClears(does.selection)

    val room = windowDp().width.dp - SideWidth - PageSide * 2
    Column(Modifier.fillMaxSize()) {
        Head(app, loading, narrow = room < 640.dp)
        if (library == null) {
            LoadingBox()
            return@Column
        }
        LaunchedEffect(Unit) { app.tabReselected.collect { if (it == Routes.DOWNLOADS) grid.animateScrollToItem(0) } }
        val coming = remember(loading) { loading.flatMap { it.items }.groupingBy { it.metaId }.eachCount() }
        val columns = ((room + PosterGap) / (PosterLeast + PosterGap)).toInt().coerceAtLeast(2)
        val beside = if (room >= 1000.dp) 2 else 1
        val still = if (room < 480.dp) DpSize(112.dp, 63.dp) else DpSize(176.dp, 99.dp)
        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize().keysOfSelection(does).forgetsFocus(kept).scrolls(grid), state = grid,
            contentPadding = PaddingValues(start = PageSide, end = PageSide, top = 26.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(PosterGap),
        ) {
            wide("moving") { Moving(app) }
            if (loading.isEmpty() && ready.isEmpty()) wide("none") { Text("No downloads yet", style = DeskText.Body, color = Palette.TextDim) }
            lines(loading, beside, "q") { Loading(it, now, still, online, does) }
            ready.filter { it !is Line.Episode }.chunked(columns).forEach { row ->
                items(row, key = { "r:${it.id}" }, contentType = { "poster" }) { Poster(it, coming, does) }
                val series = row.firstNotNullOfOrNull { line -> (line as? Line.Series)?.takeIf { it.open } } ?: return@forEach
                wide(EPISODES) { EpisodesHead(series, does) }
                lines(ready.filterIsInstance<Line.Episode>(), beside, "e") { Episode(it, still, does) }
            }
        }
    }
    ConfirmDelete(does.question) { does.question = null }
    Platform.current.downloadFolder?.let { folder ->
        val stats by app.storage.collectAsStateWithLifecycle()
        MoveQuestion(app, folder, stats)
    }
}

private const val EPISODES = "episodes"

/** As wide as the page. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

/** [beside] of them next to each other, and room below the last. */
private fun <T : Line> LazyGridScope.lines(all: List<T>, beside: Int, kind: String, line: @Composable (T) -> Unit) {
    val rows = all.chunked(beside)
    items(rows, key = { "$kind:${it.first().id}" }, span = { GridItemSpan(maxLineSpan) }, contentType = { kind }) { row ->
        Row(Modifier.padding(bottom = if (row === rows.last()) 44.dp else LineGap), horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
            repeat(beside) { place -> Box(Modifier.weight(1f)) { row.getOrNull(place)?.let { key(it.id) { line(it) } } } }
        }
    }
}

/** The series' poster goes up as far as its first episodes need to be seen. */
private suspend fun LazyGridState.showEpisodes() {
    repeat(2) { withFrameNanos { } }
    val seen = layoutInfo.visibleItemsInfo
    val head = seen.firstOrNull { it.key == EPISODES }
    val bottom = layoutInfo.viewportEndOffset
    // (Not laid out: its poster is at the lower edge.)
    val wanted = if (head == null) bottom / 2 else head.offset.y + 4 * head.size.height - bottom
    if (wanted > 0) animateScrollBy(wanted.toFloat())
}

/** The key that goes back first takes the selection away. */
@Composable
private fun EscapeClears(selection: Selection) {
    val desk = LocalDesk.current ?: return
    if (selection.ids.isNotEmpty()) desk.OnBack { selection.clear() }
}

/** The keys that are for all that is selected. A click leaves the focus where it was: the page takes it then, or they would go to another line, or nowhere. */
@Composable
private fun Modifier.keysOfSelection(does: DownloadActions): Modifier {
    val input = LocalInputModeManager.current
    return onPreviewKeyEvent(does::keyForAll).focusRequester(does.focus).focusProperties { canFocus = input.inputMode == InputMode.Touch }.focusTarget()
}

/** What the lines do, and what is selected. */
@Stable
private class DownloadActions(private val app: AppViewModel, private val menu: PageMenu, val kept: KeptFocus) {
    var lines: List<Line> = emptyList()
    var openTitle: (kind: String, metaId: String) -> Unit = { _, _ -> }
    var openSeries: (metaId: String) -> Unit = {}

    val selection = Selection()
    val focus = FocusRequester()
    var question by mutableStateOf<PendingDelete?>(null)

    /** A click, or Enter. */
    fun click(line: Line, toggle: Boolean, extend: Boolean) {
        focus.requestFocus()
        when {
            extend -> selection.extend(line.id, lines)
            toggle -> selection.toggle(line.id)
            else -> {
                selection.start(line.id)
                when (line) {
                    is Line.Loading -> details(line)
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
    fun key(event: KeyEvent, line: Line): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        when {
            event.removes -> remove(listOf(line))
            (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.Spacebar -> selection.toggle(line.id)
            else -> return false
        }
        return true
    }

    /** All that are selected, if [line] is one of them. */
    private fun meant(line: Line): List<Line> = if (line.id in selection.ids) lines.filter { it.id in selection.ids } else listOf(line)

    fun showMenu(line: Line, at: Offset) {
        val meant = meant(line)
        if (meant.size == 1) selection.clear()
        menu.show(at) { if (meant.size > 1) menuFor(meant) else menuFor(line, at) }
    }

    private fun menuFor(line: Line, at: Offset): List<MenuLine> = when (line) {
        is Line.Running -> listOfNotNull(
            when {
                line.active -> MenuLine("Pause") { app.pause(line.id) }
                line.state == DownloadState.PAUSED -> MenuLine("Resume") { app.resume(line.id) }
                line.state == DownloadState.FAILED -> MenuLine("Try again") { app.retry(line.id) }
                else -> null
            },
            if (line.state == DownloadState.FAILED) MenuLine("Choose another stream") { otherStream(line) } else null,
            MenuLine("Open details") { details(line) },
            MenuLine(line.removeName, danger = true) { remove(listOf(line)) },
        )
        // Each of them has the menu it would have alone.
        is Line.Waiting -> forAll(line.items) + MenuLine("Open details") { details(line) } +
            line.items.mapIndexed { i, one -> MenuLine("Episode ${one.episode?.number}, ${one.name}", apart = i == 0) { menu.show(at) { menuFor(one, at) } } } +
            MenuLine(Removal(listOf(line)).label, danger = true, apart = true) { remove(listOf(line)) }
        is Line.Film -> listOf(MenuLine("Play") { PlayerLauncher.play(line.movie.playRequest()) }, MenuLine("Open details") { details(line) }) + files(line) { line.movie.playRequest() }
        // (Its folder is that of its first episode.)
        is Line.Series -> listOf(MenuLine(if (line.open) "Hide the episodes" else "Show the episodes") { openSeries(line.show.metaId) }, MenuLine("Open details") { details(line) }) +
            files(line) { line.show.episodes.first().playRequest(line.show) }
        is Line.Episode -> listOf(MenuLine("Play") { PlayerLauncher.play(line.episode.playRequest(line.show)) }, MenuLine("Open details") { details(line) }) +
            files(line) { line.episode.playRequest(line.show) }
    }

    private fun files(line: Line, request: () -> PlayRequest) = fileActions(app, { remove(listOf(line)) }, request).map { MenuLine(it.label, danger = it.danger, run = it.run) }

    private fun menuFor(many: List<Line>): List<MenuLine> =
        forAll(many.filterIsInstance<Line.Loading>().flatMap { it.items }) + MenuLine(Removal(many).label, danger = true) { remove(many) }

    private fun forAll(items: List<Line.Running>): List<MenuLine> {
        fun each(name: String, wanted: (Line.Running) -> Boolean, run: (String) -> Unit): MenuLine? =
            items.filter(wanted).takeIf { it.isNotEmpty() }?.let { these -> MenuLine(name) { these.forEach { run(it.id) } } }
        return listOfNotNull(
            each("Pause", { it.active }, app::pause),
            each("Resume", { it.state == DownloadState.PAUSED }, app::resume),
            each("Try again", { it.state == DownloadState.FAILED }, app::retry),
        )
    }

    fun toggle(line: Line.Loading) = line.items.forEach {
        when {
            it.active -> app.pause(it.id)
            it.state == DownloadState.FAILED -> app.retry(it.id)
            else -> app.resume(it.id)
        }
    }

    fun details(line: Line) = when (line) {
        is Line.Loading -> line.first.let { openKnown(it.kind, it.metaId, it.title, it.poster) }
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

    /** Pictures of what is loading, by its video, the best first: they lie wide, a poster stands. */
    val scenes = mutableStateMapOf<String, List<String>>()

    suspend fun findScenes(line: Line.Running) {
        if (scenes[line.videoId].orEmpty().size > 1) return
        val meta = titleDetails(line.kind, line.metaId)
        scenes[line.videoId] = listOfNotNull(meta?.videos?.firstOrNull { it.id == line.videoId && line.episode != null }?.thumbnail, meta?.background, line.poster).filter { it.isNotBlank() }.distinct()
    }

    /** Asks first. */
    fun remove(lines: List<Line>) {
        question = when (val line = lines.singleOrNull()) {
            is Line.Running -> PendingDelete("Cancel this download?", listOf(line.title, line.subtitle).filter { it.isNotBlank() }.joinToString(" "), confirm = "Cancel download") { app.cancel(line.id) }
            is Line.Film -> PendingDelete("Delete ${line.movie.name}?", formatBytes(line.movie.sizeBytes)) { app.deleteOffline(listOf(line.movie.downloadId)) }
            is Line.Series -> PendingDelete("Delete ${line.show.name}?", "${episodesText(line.show.episodeCount)}, ${formatBytes(line.show.sizeBytes)}") { app.deleteTitle(line.show.metaId) }
            is Line.Episode -> line.episode.let { PendingDelete("Delete this episode?", "${episodeCode(it.season, it.episode)} - ${it.title}, ${formatBytes(it.sizeBytes)}") { app.deleteOffline(listOf(it.downloadId)) } }
            is Line.Waiting, null -> Removal(lines).let { all ->
                PendingDelete("${all.label}?", if (all.videos.isEmpty()) names(lines) else formatBytes(all.bytes), confirm = if (all.videos.isEmpty()) "Cancel downloads" else "Delete") {
                    all.downloads.forEach(app::cancel)
                    if (all.videos.isNotEmpty()) app.deleteOffline(all.videos)
                    selection.clear()
                }
            }
        }
    }
}

/** What is known of a title: in memory, on the device, else its addon is asked. Null: nothing. */
private suspend fun titleDetails(kind: String, id: String): MetaDetail? = TitleCache.details(kind, id) ?: try {
    val core = CoreProvider.await()
    core.savedMeta(kind, id) ?: if (Platform.current.isOnline()) core.meta(kind, id).also { TitleCache.loaded(kind, id, it) } else null
} catch (t: Throwable) {
    if (t is CancellationException) throw t
    null
}

/** The first few, each on its line. */
private fun names(lines: List<Line>): String {
    val all = lines.filterIsInstance<Line.Loading>().flatMap { it.items }.map { one -> listOf(one.title, one.subtitle).filter { it.isNotBlank() }.joinToString(" ") }
    return (all.take(5) + if (all.size > 5) listOf("and ${all.size - 5} more") else emptyList()).joinToString("\n")
}

private val Line.Running.removeName: String get() = if (state == DownloadState.FAILED) "Remove download" else "Cancel download"

// Above the lines

@Composable
private fun Head(app: AppViewModel, loading: List<Line.Loading>, narrow: Boolean) {
    val stats by app.storage.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    PageHead("Downloads", beside = {
        val space = stats?.let { "${formatBytes(it.downloadsBytes)} used, ${formatBytes(it.freeBytes)} free" }
        Text(listOfNotNull(space, if (online) null else "offline").joinToString(), style = DeskText.Body, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }) {
        val items = loading.flatMap { it.items }
        if (items.isNotEmpty()) {
            val any = items.any { it.active }
            val failed = !any && items.all { it.state == DownloadState.FAILED }
            HeadButton(if (any) "Pause all" else if (failed) "Try all again" else "Resume all", if (any) Ph.PauseLine else if (failed) Ph.Retry else Ph.Play, narrow) {
                if (any) app.pauseAll() else app.resumeAll()
            }
        }
        val folder = Platform.current.downloadFolder?.now?.collectAsStateWithLifecycle()?.value
        if (folder?.canOpen == true) HeadButton("Open folder", Ph.Folder, narrow) { app.changeFolder { it.open() } }
    }
}

@Composable
private fun HeadButton(text: String, icon: ImageVector, narrow: Boolean, onClick: () -> Unit) =
    if (narrow) SquareButton(icon, text, Modifier.padding(start = 18.dp).reaches(ButtonOver), onClick = onClick) else WordButton(text, icon, Modifier.padding(start = 28.dp), high = 44.dp, onClick = onClick)

/** Videos on their way to another folder. */
@Composable
private fun Moving(app: AppViewModel) {
    val stats by app.storage.collectAsStateWithLifecycle()
    val moving = stats?.takeIf { it.moving } ?: return
    Row(Modifier.padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        SmallWait()
        Text(moveText(moving), style = DeskText.Body, color = Palette.TextDim)
        WordButton("Stop", Ph.Close, Modifier.padding(start = 14.dp), high = 44.dp) { app.stopMoving() }
    }
}

// The lines

private val Round = RoundedCornerShape(6.dp)

/** Each line of text as high as it says, also the first and the last. */
private val Whole = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
private val Name = DeskText.Head.copy(lineHeightStyle = Whole)
private val Under = DeskText.Small.copy(lineHeightStyle = Whole)

/** What a line does with the mouse and the keys; [content] draws [Modifier.outlined] with what it gets where its picture is. */
@Composable
private fun Clickable(line: Line, does: DownloadActions, label: String, modifier: Modifier = Modifier, marked: Boolean = false, content: @Composable (picture: Modifier, picked: Boolean) -> Unit) {
    val current by rememberUpdatedState(line)
    val window = LocalWindowInfo.current
    val input = LocalInputModeManager.current
    val source = remember { MutableInteractionSource() }
    val over = source.collectIsHoveredAsState()
    val focused = source.collectIsFocusedAsState()
    val picked by remember(does, line.id) { derivedStateOf { line.id in does.selection.ids } }
    Box(
        modifier.onPreviewKeyEvent { does.key(it, current) }.menuKey { does.showMenu(current, it) }.keepsFocus(does.kept, line.id)
            .clickable(source, null, onClickLabel = label) {
                val keys = window.keyboardModifiers
                does.click(current, toggle = keys.isCtrlPressed || keys.isMetaPressed, extend = keys.isShiftPressed)
            }
            .rightClick { does.showMenu(current, it) }.handOverLink().semantics { selected = picked },
    ) { content(Modifier.outlined { marked || picked || over.value || (focused.value && input.inputMode == InputMode.Keyboard) }, picked) }
}

/** A white line a little outside of a picture, while [on]. */
private fun Modifier.outlined(on: () -> Boolean): Modifier = drawWithContent {
    drawContent()
    if (!on()) return@drawWithContent
    val line = 3.dp.toPx()
    val out = 4.dp.toPx() + line / 2
    drawRoundRect(
        Palette.Text, topLeft = Offset(-out, -out), size = Size(size.width + 2 * out, size.height + 2 * out), cornerRadius = CornerRadius(6.dp.toPx() + out), style = Stroke(line),
    )
}

/** On the picture of what is selected: the line around it is also under the mouse. */
@Composable
private fun BoxScope.Picked() = Icon(
    Ph.Check, contentDescription = null, tint = Palette.Ink, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).background(Palette.Text, CircleShape).padding(5.dp),
)

/** [pictures]: the best first, the next when one cannot be had; null: not known yet. */
@Composable
private fun Still(pictures: List<String>?, modifier: Modifier, alpha: Float = 1f, over: @Composable BoxScope.() -> Unit) = Box(modifier) {
    var at by remember(pictures) { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().clip(Round).background(Palette.Slate)) {
        pictures?.getOrNull(at)?.let {
            AsyncImage(
                imageModel(it), contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.5f), onError = { at++ },
                modifier = Modifier.fillMaxSize().alpha(alpha),
            )
        }
    }
    over()
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier, color: Color = Palette.TextDim, lines: Int = 1) =
    Text(text, style = Under, color = color, maxLines = lines, overflow = TextOverflow.Ellipsis, modifier = modifier)

@Composable
private fun Loading(line: Line.Loading, now: State<List<DownloadItem>>, still: DpSize, online: Boolean, does: DownloadActions) = Clickable(line, does, "Open ${line.name}") { picture, picked ->
    val first = line.first
    LaunchedEffect(first.videoId, online) { does.findScenes(first) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Still(does.scenes[first.videoId], picture.size(still)) { if (picked) Picked() }
        Column(Modifier.weight(1f).padding(start = 22.dp, end = 4.dp)) {
            Text(line.name, style = Name, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val failed = first.state == DownloadState.FAILED
            // (Which year a film that failed is from says nothing about it.)
            if (line.which.isNotEmpty() && (!failed || first.episode != null)) Small(line.which)
            when {
                failed -> Small(first.note ?: "The download failed", lines = 4)
                first.begun || first.state == DownloadState.DOWNLOADING -> HowFar(first, now)
                else -> Small(waitingFor(first))
            }
        }
        LineButtons(line, does)
    }
}

/** The line, and below it figures: only what is different is composed or drawn again. */
@Composable
private fun HowFar(line: Line.Running, now: State<List<DownloadItem>>) {
    val item = remember(line.id) { derivedStateOf { now.value.firstOrNull { it.id == line.id } } }
    TimeLine({ item.value?.progress ?: 0f }, Modifier.padding(top = 11.dp, bottom = 8.dp), color = if (line.active) Palette.Text else Palette.TextFaint)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Figures(Modifier.weight(1f)) { item.value?.let(::sizesText) }
        if (line.state == DownloadState.DOWNLOADING) Figures { item.value?.etaSecs?.let(::formatEta) } else Small(waitingFor(line))
    }
}

@Composable
private fun Figures(modifier: Modifier = Modifier, text: () -> String?) {
    val shown by remember { derivedStateOf { text().orEmpty() } }
    Small(shown, modifier)
}

@Composable
private fun RowScope.LineButtons(line: Line.Loading, does: DownloadActions) = Row(Modifier.offset(x = ButtonOver), verticalAlignment = Alignment.CenterVertically) {
    val state = line.first.state
    when {
        state == DownloadState.FAILED -> WordButton("Try again", Ph.Retry, Modifier.padding(horizontal = ButtonOver + 14.dp), high = 44.dp) { does.toggle(line) }
        state == DownloadState.PAUSED -> SquareButton(Ph.Play, "Resume", tint = Palette.TextDim) { does.toggle(line) }
        // One that waits has nothing to pause yet: that is in its menu.
        state == DownloadState.DOWNLOADING || state == DownloadState.PREPARING || line.first.begun -> SquareButton(Ph.Pause, "Pause", tint = Palette.TextDim) { does.toggle(line) }
    }
    SquareButton(Ph.Close, if (line.items.size > 1) Removal(listOf(line)).label else line.first.removeName, tint = Palette.TextDim) { does.remove(listOf(line)) }
}

/** [coming]: how many episodes of a title are on their way. */
@Composable
private fun Poster(line: Line, coming: Map<String, Int>, does: DownloadActions) {
    val bottom = Modifier.padding(bottom = 26.dp)
    when (line) {
        is Line.Film -> line.movie.let {
            PosterOf(line, it.posterPath, it.name, formatBytes(it.sizeBytes) + if (it.watched) ", watched" else "", watchedPart(it.watched, it.positionMs, it.durationMs), "Play", does, bottom)
        }
        is Line.Series -> line.show.let { PosterOf(line, it.posterPath, it.name, underSeries(it, coming[it.metaId] ?: 0), 0f, if (line.open) "Hide the episodes" else "Show the episodes", does, bottom, marked = line.open) }
        else -> Unit
    }
}

/** 0: nothing to show. */
private fun watchedPart(watched: Boolean, positionMs: Long, durationMs: Long): Float = if (watched || positionMs <= 0 || durationMs <= 0) 0f else positionMs.toFloat() / durationMs

@Composable
private fun PosterOf(line: Line, poster: String?, name: String, under: String, part: Float, label: String, does: DownloadActions, modifier: Modifier, marked: Boolean = false) =
    Clickable(line, does, "$label $name", modifier, marked) { picture, picked ->
        Column {
            Box(picture.fillMaxWidth().aspectRatio(2f / 3f)) {
                Artwork(poster, name, Modifier.fillMaxSize().clip(Round))
                if (picked) Picked()
            }
            if (part > 0f) TimeLine({ part }, Modifier.padding(top = 10.dp, bottom = 7.dp)) else Spacer(Modifier.height(21.dp))
            Small(under)
        }
    }

@Composable
private fun EpisodesHead(line: Line.Series, does: DownloadActions) = Row(Modifier.padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(line.show.name, style = DeskText.Head, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    WordButton("All episodes", Ph.List, Modifier.padding(horizontal = 14.dp), high = 44.dp) { does.details(line) }
    SquareButton(Ph.Close, "Close", Modifier.offset(x = ButtonOver), tint = Palette.TextDim) { does.openSeries(line.show.metaId) }
}

@Composable
private fun Episode(line: Line.Episode, still: DpSize, does: DownloadActions) = Clickable(line, does, "Play") { picture, picked ->
    val episode = line.episode
    val part = watchedPart(episode.watched, episode.positionMs, episode.durationMs)
    Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
        Still(remember(line) { listOfNotNull(episode.thumbnailPath, line.show.posterPath) }, picture.size(still), alpha = if (episode.watched) 0.45f else 1f) {
            if (part > 0f) TimeLine({ part }, Modifier.align(Alignment.BottomCenter).padding(8.dp))
            if (picked) Picked()
        }
        Column(Modifier.weight(1f)) {
            Text(
                "${episode.episode}. ${episode.title}", style = if (episode.watched) Name.copy(fontWeight = FontWeight.Medium) else Name,
                color = if (episode.watched) Palette.TextDim else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (part > 0f) Small(formatEta((episode.durationMs - episode.positionMs) / 1000), color = Palette.Lamp) else if (episode.watched) Small("Watched", color = Palette.TextFaint)
            Small(listOfNotNull(seasonOf(line.show, episode.season), formatBytes(episode.sizeBytes)).joinToString())
        }
    }
}

/** Said only where there are episodes of several. */
private fun seasonOf(show: OfflineShow, season: Int): String? = if (show.seasons.size < 2) null else if (season == 0) "Specials" else "Season $season"
