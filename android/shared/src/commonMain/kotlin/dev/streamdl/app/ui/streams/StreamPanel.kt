package dev.streamdl.app.ui.streams

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.live.clockText
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.SideArrows
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.pressWithMenu
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.offlineRequest
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.ErrorOutline
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.OpenInNew
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// The streams of a film or an episode on a computer: a list beside what the title is about, one low
// row for each. (By touch they are in a sheet: StreamsSheet.kt.)

private class PanelRow(val key: String, val stream: StreamItem, val look: StreamLook)

/** Reads each stream once, whatever is chosen. */
private class Looks(private val title: String) {
    private val one = Mutex()
    private val known = HashMap<String, PanelRow>()

    suspend fun rows(sections: List<StreamSection>, chosen: String?, order: StreamOrder): List<PanelRow> = withContext(Dispatchers.Default) {
        one.withLock {
            sections.filter { chosen == null || it.key == chosen }.flatMap { section ->
                section.streams.map { stream ->
                    val key = "${section.key}:${stream.id}"
                    known.getOrPut(key) { PanelRow(key, stream, lookOf(stream, section.addonName, title)) }
                }
            }.inOrder(order) { it.look }
        }
    }
}

private object OrderStore {
    private val store by lazy { Platform.current.settings("streams") }
    var order: StreamOrder
        get() = StreamOrder.entries.firstOrNull { it.name == store.getString("order") } ?: StreamOrder.Addons
        set(value) = store.putString("order", value.name)
}

/** The streams [vm] was asked for. [stoppedAt]: where this video was left, in milliseconds. */
@Composable
internal fun StreamPanel(app: AppViewModel, vm: StreamsViewModel, stoppedAt: Long, onOpenDownloads: () -> Unit, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val target = state.target ?: return
    val video = target.snapshot
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val offline = offlineFiles[offlineKey(video.metaId, video.videoId)]
    // Not out yet, and nothing to play (a leaked episode is shown as any other): just that is said.
    val notOut = target.notOut && !state.loading && state.sections.none { s -> s.streams.any { it.source !is StreamSource.External } }
    val sections = if (notOut) emptyList() else state.sections
    val choices = remember(sections, state.loading) { addonChoices(sections, state.loading) }
    val chosen = state.addon?.takeIf { key -> choices.any { it.key == key && it.enabled } }
    var order by remember { mutableStateOf(OrderStore.order) }
    val looks = remember(target) { Looks(target.title) }
    val rows by produceState(emptyList<PanelRow>(), looks, sections, chosen, order) { value = looks.rows(sections, chosen, order) }
    val list = remember(target, chosen, order) { LazyListState() }
    val arrowIcon = rememberVectorPainter(Icons.Rounded.Download)
    OnDeskKey(DeskKeys.refresh) { if (!state.loading) vm.reload() }

    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(52.dp).bottomLine().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.Bottom) {
            Tabs(sections, choices, chosen, state.loading, Modifier.weight(1f), vm::choose)
            if (sections.any { it.streams.size > 1 }) Select(order.label, Modifier.padding(start = 10.dp, bottom = 6.dp), name = "The order of the streams", quiet = true) {
                StreamOrder.entries.map { MenuLine(it.label, chosen = it == order) { order = it; OrderStore.order = it } }
            }
        }
        state.notice?.let { Strip(asSentence(it), Palette.Rose, listOf("Close" to { vm.notice(null) })) }
        if (offline == null) Queued(app, target, onOpenDownloads)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().scrolls(list), state = list, contentPadding = PaddingValues(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 16.dp)) {
            if (offline != null) item(key = "device") { SavedRow(offline, stoppedAt) { PlayerLauncher.play(offlineRequest(target, offline)) } }
            if (chosen == null && !state.loading && sections.none { it.streams.isNotEmpty() } && state.notice == null) item(key = "none") { Nothing(sections, notOut, vm) }
            val one = chosen?.let { key -> sections.firstOrNull { it.key == key } }
            if (rows.isEmpty() && (if (one == null) state.loading else one.pending)) item(key = "wait") { Waiting(if (one == null) "Asking your addons" else "Asking ${one.addonName}") }
            if (one?.error != null) item(key = "error") { Failed(one, state.loading, vm) }
            items(rows, key = { it.key }, contentType = { "stream" }) { row -> StreamLine(app, vm, row, target, stoppedAt, offline, arrowIcon, onOpenDownloads) }
            // Only links to other apps and pages, or only what this app cannot open.
            if (chosen == null && !state.loading && rows.isNotEmpty() && rows.none { it.stream.playable }) item(key = "elsewhere") {
                DeskButton("Browse addons", Modifier.padding(10.dp)) { AppLinks.browseAddons(Provides.Streams) }
            }
            if (state.loading && sections.isNotEmpty() && sections.none { it.pending }) item(key = "more") { Waiting("Waiting for more addons") }
        }
    }
}

internal fun Modifier.bottomLine(): Modifier = drawBehind { drawRect(Palette.Line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx())) }

/** All of them, and each addon alone. One that has not answered shows that it is awaited. */
@Composable
private fun Tabs(sections: List<StreamSection>, choices: List<AddonChoice>, chosen: String?, loading: Boolean, modifier: Modifier, onChoose: (String?) -> Unit) {
    val scroll = rememberScrollState()
    SideArrows(scroll, pictures = null, modifier) { inner ->
        Row(inner.horizontalScroll(scroll).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (choices.isEmpty()) {
                // With one addon there is nothing to choose.
                val only = sections.singleOrNull { it.filled || it.pending } ?: sections.firstOrNull()
                if (only != null) Tab(AddonChoice(only.key, only.addonName, only.streams.size.takeIf { it > 0 }, pending = loading), on = true, null)
            }
            choices.forEach { Tab(it, on = it.key == chosen) { onChoose(it.key) } }
        }
    }
}

@Composable
private fun Tab(choice: AddonChoice, on: Boolean, onClick: (() -> Unit)?) {
    Row(
        Modifier.height(40.dp).then(if (onClick == null) Modifier else Modifier.press(4.dp, enabled = choice.enabled, role = Role.Tab, onClick = onClick)).semantics { selected = on }
            .drawBehind { if (on) drawRect(Palette.Amber, topLeft = Offset(0f, size.height - 2.dp.toPx()), size = Size(size.width, 2.dp.toPx())) }.padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(choice.label, style = if (on) DeskText.Strong else DeskText.Body, color = if (on) Palette.Text else if (choice.enabled) Palette.TextDim else Palette.Outline, maxLines = 1)
        choice.count?.let { Text(it.toString(), style = DeskText.Figures, color = Palette.TextFaint, maxLines = 1) }
        if (choice.pending) CircularProgressIndicator(Modifier.size(12.dp), color = Palette.TextFaint, strokeWidth = 2.dp)
        else if (choice.failed) Icon(Icons.Rounded.ErrorOutline, contentDescription = "No answer", tint = Palette.TextFaint, modifier = Modifier.size(15.dp))
    }
}

/** A line about all of the list, with what can be done. */
@Composable
private fun Strip(text: String, color: Color, actions: List<Pair<String, () -> Unit>>) {
    Row(Modifier.fillMaxWidth().bottomLine().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = DeskText.Figures, color = color, modifier = Modifier.weight(1f).padding(end = 8.dp))
        actions.forEach { (label, run) -> TextAction(label, onClick = run) }
    }
}

/** A word that can be clicked. */
@Composable
internal fun TextAction(text: String, color: Color = Palette.Text, onClick: () -> Unit) {
    Text(text, style = DeskText.Strong, color = color, maxLines = 1, modifier = Modifier.press(6.dp, onClick = onClick).padding(horizontal = 9.dp, vertical = 5.dp))
}

/** The download of this video: how far it is. */
@Composable
private fun Queued(app: AppViewModel, target: StreamsTarget, onOpenDownloads: () -> Unit) {
    val video = target.snapshot
    val items by rememberDownloads(app, video.metaId, video.videoId) { it.metaId == video.metaId && it.videoId == video.videoId }
    var cancelling by remember(target) { mutableStateOf(false) }
    val item = items.firstOrNull() ?: return
    val part = "${(item.progress * 100).toInt()}%"
    val failed = item.state == DownloadState.FAILED
    Strip(
        when (item.state) {
            DownloadState.DOWNLOADING -> "Downloading: $part"
            DownloadState.PAUSED -> "Download paused at $part"
            DownloadState.FAILED -> "Download failed: ${asSentence(item.error ?: "see Downloads")}"
            // A torrent the app fetches itself can wait for long: for people who share it.
            else -> item.error?.takeIf { Torrents.gate.enabled }?.let(::asSentence) ?: "Waiting to download"
        },
        if (failed) Palette.Rose else Palette.TextDim,
        if (failed) listOf("Retry" to { app.retry(item.id) }, "Remove" to { app.cancel(item.id) }) else listOf("View" to onOpenDownloads, "Cancel" to { cancelling = true }),
    )
    if (cancelling) AskFirst("Cancel this download?", yes = "Cancel download", no = "Keep", onNo = { cancelling = false }) {
        cancelling = false
        app.cancel(item.id)
    }
}

@Composable
private fun Waiting(text: String) = Row(Modifier.padding(horizontal = 10.dp, vertical = 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    SmallWait()
    Text(text, style = DeskText.Body, color = Palette.TextDim)
}

@Composable
private fun Nothing(sections: List<StreamSection>, notOut: Boolean, vm: StreamsViewModel) = Column(Modifier.padding(horizontal = 10.dp, vertical = 14.dp), Arrangement.spacedBy(4.dp)) {
    Text(if (notOut) "Not out yet" else "No streams found", style = DeskText.Head)
    commonFailure(sections)?.let { Text(asSentence(it), style = DeskText.Body, color = Palette.TextDim) }
    if (!notOut) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
        if (sections.any { it.error != null }) DeskButton("Retry", onClick = vm::reload)
        DeskButton("Browse addons") { AppLinks.browseAddons(Provides.Streams) }
    }
}

/** The addon could not be asked, or did not give any: why, and what can help. */
@Composable
private fun Failed(section: StreamSection, loading: Boolean, vm: StreamsViewModel) = Column(Modifier.padding(horizontal = 10.dp, vertical = 14.dp), Arrangement.spacedBy(12.dp)) {
    val uriHandler = LocalUriHandler.current
    Text(asSentence(section.error.orEmpty()), style = DeskText.Body, color = Palette.TextDim)
    val refused = section.group?.refused == true
    val setUp by produceState<String?>(null, section.addonUrl, refused) { value = if (refused) configurePage(section.addonUrl) else null }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // (The address can hold the user's keys: it is not named.)
        setUp?.let { page -> DeskButton("Configure") { if (!uriHandler.openOutside(page)) vm.notice("No browser can open the page of ${section.addonName}") } }
        DeskButton("Retry", enabled = !loading, onClick = vm::reload)
    }
}

/** The video that is on this computer: the first of the list, also without a connection. */
@Composable
internal fun SavedRow(file: OfflineFile, stoppedAt: Long, onPlay: () -> Unit) {
    val name = remember(file) { file.filePath.substringAfterLast('/').substringAfterLast('\\') }
    PanelLine(
        remember(name) { lookOf(asStream(name), "Downloaded", "") }, color = Palette.Text, note = if (stoppedAt > 0) "Watched until ${clockText(stoppedAt)}" else null, noteColor = Palette.TextDim,
        label = "Play the download", menu = { emptyList() }, onClick = onPlay,
    ) { Icon(Icons.Rounded.Check, contentDescription = "Downloaded", tint = Palette.Mint, modifier = Modifier.size(18.dp)) }
}

/** A file's name, to be read like a stream's. */
private fun asStream(name: String) = StreamItem(
    id = name, name = null, description = name.substringBeforeLast('.'), source = StreamSource.Url(""), filename = name, sizeBytes = null, headers = emptyMap(), bingeGroup = null,
    addonUrl = "", addonName = "", kind = "", metaId = "", videoId = "", playable = true, downloadable = false,
)

@Composable
private fun StreamLine(app: AppViewModel, vm: StreamsViewModel, row: PanelRow, target: StreamsTarget, stoppedAt: Long, offline: OfflineFile?, arrowIcon: Painter, onOpenDownloads: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val stream = row.stream
    val key = state.keys[stream.id].orEmpty()
    // (Of the downloads only this one: the list changes twice a second while one runs.)
    val items by rememberDownloads(app, key, target) { (key.isNotEmpty() && it.streamKey == key) || (it.metaId == target.snapshot.metaId && it.videoId == target.snapshot.videoId && it.state != DownloadState.FAILED) }
    val item = items.firstOrNull { key.isNotEmpty() && it.streamKey == key }
    val seenKeys by app.streamKeys.collectAsStateWithLifecycle()
    val done = key.isNotEmpty() && (key in state.doneKeys || (offline != null && seenKeys[offline.downloadId] == key))
    var starting by remember(stream) { mutableStateOf(false) }
    val arrow = arrowState(item, done, starting)
    val external = stream.source as? StreamSource.External
    val uriHandler = LocalUriHandler.current
    val resolving = state.resolvingId == stream.id
    val last = key.isNotEmpty() && key == state.lastKey
    val canPlay = stream.playable || external != null
    val blocked = offline != null || items.isNotEmpty()
    val download = {
        when (arrow) {
            is ArrowState.Idle -> {
                starting = true
                app.startDownload(stream, target.snapshot) { error ->
                    starting = false
                    if (error != null) vm.notice(error)
                }
            }
            is ArrowState.Failed -> if (item != null) app.retry(item.id)
            is ArrowState.Paused -> if (item != null) app.resume(item.id)
            is ArrowState.Done -> Unit
            else -> onOpenDownloads()
        }
    }
    PanelLine(
        row.look, color = if (canPlay) Palette.Text else Palette.TextFaint,
        note = if (!last) null else if (stoppedAt > 0) "Watched until ${clockText(stoppedAt)}" else "Last played", noteColor = Palette.Amber,
        label = if (resolving) "Stop loading" else null, enabled = canPlay,
        menu = {
            listOfNotNull(
                MenuLine("Watch", Icons.Rounded.PlayArrow) { vm.play(stream) }.takeIf { stream.playable },
                MenuLine("Download", Icons.Rounded.Download) { download() }.takeIf { !target.channel && stream.downloadable && !blocked && arrow is ArrowState.Idle },
                OtherPlayer.labelFor(stream)?.let { MenuLine(it, Icons.AutoMirrored.Rounded.OpenInNew) { vm.openElsewhere(stream) } },
            )
        },
        onClick = {
            when {
                resolving -> vm.cancelPlay()
                external != null -> if (!uriHandler.openOutside(external.url)) vm.notice("No app can open this link")
                // It is here already.
                done && offline != null -> PlayerLauncher.play(offlineRequest(target, offline))
                else -> vm.play(stream)
            }
        },
    ) {
        when {
            resolving -> CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = "Loading" }, strokeWidth = 2.dp, color = Palette.Amber)
            external != null -> Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(17.dp))
            target.channel || (!stream.downloadable && arrow is ArrowState.Idle) -> Unit
            else -> DeskArrow(arrow, "Download ${row.look.name}", enabled = !blocked, arrowIcon, onClick = download)
        }
    }
}

/** The row itself. [end]: what is in the place of 32 dp at its end. */
@Composable
private fun PanelLine(
    look: StreamLook, color: Color, note: String?, noteColor: Color, label: String?, menu: () -> List<MenuLine>, enabled: Boolean = true, onClick: () -> Unit, end: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    // The columns grow with the size of the text.
    val larger = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(
        Modifier.fillMaxWidth().pressWithMenu(menu, enabled = enabled, label = label, source = source, onClick = onClick).padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(52.dp * larger)) {
            if (look.quality.isNotEmpty()) Text(look.quality, style = Quality, color = color, maxLines = 1, softWrap = false)
            look.more?.let { Text(it, style = More, color = Palette.Amber, maxLines = 1) }
        }
        Column(Modifier.weight(1f)) {
            Text(look.name, style = DeskText.Body, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val facts = remember(look, note) {
                buildAnnotatedString {
                    if (note != null) withStyle(SpanStyle(color = noteColor)) { append(note) }
                    look.facts.forEach { if (length > 0) append("   "); append(it) }
                }
            }
            Text(facts, style = DeskText.Small, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(look.size.orEmpty(), style = DeskText.Figures, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(66.dp * larger))
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { end() }
    }
}

private val Quality = TextStyle(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold)
private val More = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)

/** The download button of a row: starts it, and shows how far it is. [name]: what it does. [icon]: the arrow, one for all rows. */
@Composable
internal fun DeskArrow(arrow: ArrowState, name: String, enabled: Boolean, icon: Painter, onClick: () -> Unit) {
    if (arrow is ArrowState.Done) return Icon(Icons.Rounded.Check, contentDescription = "Downloaded", tint = Palette.Mint, modifier = Modifier.size(18.dp))
    if (arrow is ArrowState.Starting) return CircularProgressIndicator(Modifier.size(17.dp).semantics { contentDescription = name }, color = Palette.Amber, strokeWidth = 2.dp)
    val can = enabled || arrow !is ArrowState.Idle
    Box(Modifier.size(32.dp).press(enabled = can, onClick = onClick).semantics { contentDescription = said(arrow) ?: name }, contentAlignment = Alignment.Center) {
        when (arrow) {
            is ArrowState.Running -> Ring(arrow.progress, Palette.Amber, 20.dp)
            is ArrowState.Paused -> {
                Ring(arrow.progress, Palette.TextDim, 22.dp)
                Icon(Icons.Rounded.Pause, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(12.dp))
            }
            is ArrowState.Queued -> Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(17.dp))
            is ArrowState.Failed -> Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Palette.Rose, modifier = Modifier.size(18.dp))
            else -> Icon(icon, contentDescription = null, tint = if (can) Palette.TextDim else Palette.Outline, modifier = Modifier.size(18.dp))
        }
    }
}

private fun said(arrow: ArrowState): String? = when (arrow) {
    is ArrowState.Running -> "Downloading, ${(arrow.progress * 100).toInt()}%. Show the downloads"
    is ArrowState.Paused -> "Resume the download"
    is ArrowState.Queued -> "Queued. Show the downloads"
    is ArrowState.Failed -> "Retry the download"
    else -> null
}

/** Before something is thrown away. */
@Composable
internal fun AskFirst(question: String, yes: String, no: String, text: String? = null, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo, title = { Text(question, style = DeskText.Head) }, text = text?.let { { Text(it, style = DeskText.Body, color = Palette.TextDim) } },
    confirmButton = { TextAction(yes, Palette.Rose, onYes) }, dismissButton = { TextAction(no, Palette.TextDim, onNo) },
    containerColor = Palette.Slate, shape = RoundedCornerShape(12.dp),
)
