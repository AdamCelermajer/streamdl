package dev.streamdl.app.ui.streams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.Provides
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.WordGap
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.detail.offlineRequest
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// The streams of a film or an episode on a computer: a list beside what the title is about, without
// anything around it. (By touch they are in a sheet: StreamsSheet.kt.)

/** [addon]: named in the row, where the streams of several addons are mixed. */
internal class PanelRow(val key: String, val stream: StreamItem, val look: StreamLook, val addon: String?)

/** What stands under one heading; all of it without one ([section] null) in an order that mixes the addons. [rest]: what is not ready, behind a line of its own. */
internal class PanelPart(val section: StreamSection?, val rows: List<PanelRow>, val rest: List<PanelRow> = emptyList())

/** Reads each stream once, whatever is chosen. (An addon that is asked again can have another stream in the same place.) */
internal class Looks(private val title: String) {
    private val one = Mutex()
    private val known = HashMap<String, Pair<StreamItem, StreamLook>>()

    private fun of(key: String, stream: StreamItem, addon: String): StreamLook =
        (known[key]?.takeIf { it.first == stream } ?: (stream to lookOf(stream, addon, title)).also { known[key] = it }).second

    /** [named]: each row says its addon, also where that stands above it. */
    suspend fun parts(sections: List<StreamSection>, chosen: String?, order: StreamOrder, named: Boolean = false): List<PanelPart> = withContext(Dispatchers.Default) {
        one.withLock {
            val shown = sections.filter { chosen == null || it.key == chosen }
            val mixed = order != StreamOrder.Addons || chosen != null
            val parts = shown.map { section ->
                PanelPart(section, section.streams.map { stream ->
                    val key = "${section.key}:${stream.id}"
                    PanelRow(key, stream, of(key, stream, section.addonName), section.addonName.takeIf { named || (mixed && shown.size > 1) })
                })
            }
            if (mixed) listOf(PanelPart(null, parts.flatMap { it.rows }.inOrder(order) { it.look })) else parts.filter { it.rows.isNotEmpty() || it.section?.error != null }
        }
    }
}

internal object OrderStore {
    private val store by lazy { Platform.current.settings("streams") }
    var order: StreamOrder
        get() = StreamOrder.entries.firstOrNull { it.name == store.getString("order") } ?: StreamOrder.Addons
        set(value) = store.putString("order", value.name)
}

/**
 * The streams [vm] was asked for. [stoppedAt]: where this video was left, in milliseconds. [onEpisodes]: the way back to the
 * episodes, if this is one; [back] is for the keys that go there. [opened]: the addons whose streams that are not ready are
 * shown too ("": those of all, in an order that mixes them).
 */
@Composable
internal fun StreamPanel(
    app: AppViewModel, vm: StreamsViewModel, stoppedAt: Long, opened: MutableState<List<String>>, onOpenDownloads: () -> Unit, modifier: Modifier = Modifier, onEpisodes: (() -> Unit)? = null, back: Modifier = Modifier,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val target = state.target ?: return
    val video = target.snapshot
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val offline = offlineFiles[offlineKey(video.metaId, video.videoId)]
    val streamKeys by app.streamKeys.collectAsStateWithLifecycle()
    // Not out yet, and nothing to play (a leaked episode is shown as any other): just that is said.
    val notOut = target.notOut && !state.loading && state.sections.none { s -> s.streams.any { it.source !is StreamSource.External } }
    val sections = if (notOut) emptyList() else state.sections
    val choices = remember(sections, state.loading) { addonChoices(sections, state.loading) }
    val chosen = state.addon?.takeIf { key -> choices.any { it.key == key && it.enabled } }
    var order by remember { mutableStateOf(OrderStore.order) }
    val looks = remember(target) { Looks(target.title) }
    val parts by produceState(emptyList<PanelPart>(), looks, sections, chosen, order) { value = looks.parts(sections, chosen, order) }
    val list = remember(target, chosen, order) { LazyListState() }
    val arrowIcon = rememberVectorPainter(Ph.Download)
    OnDeskKey(DeskKeys.refresh) { if (!state.loading) vm.reload() }

    val one = chosen?.let { key -> sections.firstOrNull { it.key == key } }
    val count = remember(parts) { parts.sumOf { it.rows.size } }
    val waiting = if (one == null) state.loading else one.pending
    val nothing = count == 0 && !waiting && (one != null || sections.none { it.streams.isNotEmpty() })
    val heading = when {
        count > 0 -> if (count == 1) "1 stream" else "$count streams"
        notOut -> "Not out yet"
        nothing -> "No streams found"
        else -> "Looking for streams"
    }
    // The file that is here stands above all: as the addon's stream it is, if it is one of these.
    val here = offline?.let { streamKeys[it.downloadId] }
    val saved = remember(state.doneKeys, here) { state.doneKeys + listOfNotNull(here) }
    val mine = remember(parts, state.keys, saved, offline == null) {
        if (offline == null) null else parts.firstNotNullOfOrNull { part ->
            part.rows.firstOrNull { state.keys[it.stream.id] in saved }?.let { PanelRow(it.key, it.stream, it.look, it.addon ?: part.section?.addonName.takeIf { parts.size > 1 }) }
        }
    }
    val loading by remember(app, video) { app.downloads.map { all -> all.filter { it.metaId == video.metaId && it.videoId == video.videoId }.mapTo(HashSet()) { it.streamKey } }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(emptySet())
    val folded = remember(parts, state.keys, state.lastKey, saved, loading, mine) {
        parts.map { part ->
            val (shown, rest) = part.rows.filter { it.key != mine?.key }.folded({ it.look.ready }) { row -> state.keys[row.stream.id].let { !it.isNullOrEmpty() && (it == state.lastKey || it in saved || it in loading) } }
            PanelPart(part.section, shown, rest)
        }
    }

    // An addon that answers later can stand above the first one, and so can a download that has just ended: who has not scrolled stays at the top. (The list would go along with what was there.)
    DisposableEffect(folded, offline == null) {
        if (!list.canScrollBackward) list.requestScrollToItem(0)
        onDispose { }
    }

    Column(modifier) {
        Bar {
            // (With little room the name of the addon is cut, not this.)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onEpisodes == null) Text(heading, style = DeskText.Head, maxLines = 1)
                else Row(
                    back.offset(x = (-8).dp).height(42.dp).press(8.dp, onClick = onEpisodes).padding(start = 8.dp, end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ph.Back, contentDescription = null, modifier = Modifier.size(24.dp))
                    Text("Episodes", style = DeskText.Head, maxLines = 1)
                }
                if (waiting) SmallWait(Modifier.padding(start = 14.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (choices.isNotEmpty()) Select(one?.addonName ?: "All addons", Modifier.offset(x = 10.dp), name = "Addon", style = MenuText) {
                    choices.filter { it.enabled }.map { MenuLine(inMenu(it), chosen = it.key == chosen) { vm.choose(it.key) } }
                }
            }
            if (sections.any { it.streams.size > 1 }) Select(order.label, Modifier.offset(x = 12.dp), name = "The order of the streams", style = MenuText) {
                StreamOrder.entries.map { MenuLine(it.label, chosen = it == order) { order = it; OrderStore.order = it } }
            }
        }
        state.notice?.let { Strip(asSentence(it), Palette.Rose, listOf("Close" to { vm.notice(null) })) }
        if (offline == null) Stopped(app, target)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().endsInGround().scrolls(list), state = list, contentPadding = PaddingValues(bottom = FADE)) {
            if (offline != null) {
                item(key = "device", contentType = "from") { From("Downloaded") }
                item(key = "saved", contentType = "stream") {
                    if (mine != null) StreamLine(app, vm, mine, target, stoppedAt, offline, arrowIcon, onOpenDownloads)
                    // (Where another stream was watched, that one says so.)
                    else SavedRow(offline, if (state.lastKey == null || state.lastKey in saved) stoppedAt else 0) { PlayerLauncher.play(offlineRequest(target, offline)) }
                }
            }
            if (count == 0 && onEpisodes != null) item(key = "heading") { Text(heading, style = DeskText.Head, modifier = Modifier.padding(start = 16.dp, top = 20.dp)) }
            if (nothing && one == null) item(key = "none") { Nothing(sections, notOut, vm) }
            if (one?.error != null) item(key = "error") { Failed(one, state.loading, vm) }
            folded.forEach { part ->
                val section = part.section
                if (section != null && !nothing && (part.rows.isNotEmpty() || part.rest.isNotEmpty() || section.error != null)) item(key = section.key, contentType = "from") { From(section.addonName, section.streams.size, section.error) }
                fun lines(rows: List<PanelRow>) = items(rows, key = { it.key }, contentType = { "stream" }) { row -> StreamLine(app, vm, row, target, stoppedAt, offline, arrowIcon, onOpenDownloads) }
                lines(part.rows)
                if (part.rest.isEmpty()) return@forEach
                val of = section?.key.orEmpty()
                val open = of in opened.value
                item(key = "rest:$of", contentType = "rest") { NotReady(part.rest.size, open) { opened.value = if (open) opened.value - of else opened.value + of } }
                if (open) lines(part.rest)
            }
            // Only links to other apps and pages, or only what this app cannot open.
            if (one == null && !waiting && count > 0 && parts.none { part -> part.rows.any { it.stream.playable } }) item(key = "elsewhere") { BrowseAddons(Modifier.padding(start = 16.dp, top = 10.dp)) }
        }
    }
}

/** An addon in the menu, with what there is of it. */
private fun inMenu(choice: AddonChoice): String = when {
    choice.key == null -> "All addons"
    choice.failed -> "${choice.label}, no answer"
    choice.count == null -> choice.label
    else -> "${choice.label}, ${choice.count}"
}

/** Above a list at the side: what it is, and what can be chosen for all of it. */
@Composable
internal fun Bar(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).height(44.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, content = content)

internal val MenuText = DeskText.Body.copy(fontWeight = FontWeight.Medium)

/** With all of its line height, also above the first line and below the last one: lines under each other stand evenly. */
internal fun TextStyle.whole() = copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))

private val FromText = DeskText.Body.copy(fontWeight = FontWeight(650)).whole()
private val CountText = DeskText.Body.whole()

/** So much of a list at its lower end fades away, and can be scrolled free of it. */
internal val FADE = 70.dp

/** A list that has no edge below: it goes over into the page. */
@Composable
internal fun Modifier.endsInGround(): Modifier {
    val ground = LocalGround.current
    return drawWithContent {
        drawContent()
        val top = size.height - FADE.toPx()
        drawRect(Brush.verticalGradient(0f to ground.color.copy(alpha = 0f), 1f to ground.color, startY = top, endY = size.height), topLeft = Offset(0f, top))
    }
}

/** Whose the streams below are. [error]: why it gave none. */
@Composable
private fun From(name: String, count: Int = 0, error: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp), Arrangement.spacedBy(10.dp)) {
        Text(name, style = FromText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        val more = if (count > 0) count.toString() else error?.let(::asSentence)
        if (more != null) Text(more, style = CountText, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What has to be fetched before it can be played, in one line. */
@Composable
private fun NotReady(count: Int, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp).press(8.dp, label = if (open) "Hide them" else "Show them", onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Ph.Down, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(16.dp).rotate(if (open) 0f else -90f))
        Text("$count not ready", style = MenuText, color = Palette.TextDim, maxLines = 1)
    }
}

/** A line about all of the list, with what can be done. */
@Composable
private fun Strip(text: String, color: Color, actions: List<Pair<String, () -> Unit>>) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 7.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = DeskText.Body, color = color, modifier = Modifier.weight(1f).padding(end = 8.dp))
        actions.forEach { (label, run) -> TextAction(label, onClick = run) }
    }
}

/** A word that can be clicked. */
@Composable
internal fun TextAction(text: String, color: Color = Palette.Text, onClick: () -> Unit) {
    Text(text, style = DeskText.Strong, color = color, maxLines = 1, modifier = Modifier.press(6.dp, onClick = onClick).padding(horizontal = 9.dp, vertical = 5.dp))
}

/** Why the download of this video does not go on. (How far it is stands on its button.) */
@Composable
private fun Stopped(app: AppViewModel, target: StreamsTarget) {
    val video = target.snapshot
    val items by rememberDownloads(app, video.metaId, video.videoId) { it.metaId == video.metaId && it.videoId == video.videoId && (it.state == DownloadState.FAILED || it.error != null) }
    val item = items.firstOrNull() ?: return
    if (item.state == DownloadState.FAILED) Strip(
        "Download failed: ${asSentence(item.error ?: "see Downloads")}", Palette.Rose, listOf("Try again" to { app.retry(item.id) }, "Remove" to { app.cancel(item.id) }),
    )
    // A torrent the app fetches itself can wait for long: for people who share it.
    else if (Torrents.gate.enabled) Strip(asSentence(item.error.orEmpty()), Palette.TextDim, emptyList())
}

@Composable
private fun BrowseAddons(modifier: Modifier = Modifier) = WordButton("Browse addons", Ph.Addons, modifier, high = 44.dp) { AppLinks.browseAddons(Provides.Streams) }

@Composable
private fun Nothing(sections: List<StreamSection>, notOut: Boolean, vm: StreamsViewModel) = Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
    commonFailure(sections)?.let { Text(asSentence(it), style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(bottom = 8.dp)) }
    if (!notOut) Row(horizontalArrangement = Arrangement.spacedBy(WordGap)) {
        if (sections.any { it.error != null }) WordButton("Try again", Ph.Retry, high = 44.dp, onClick = vm::reload)
        BrowseAddons()
    }
}

/** The addon could not be asked, or did not give any: why, and what can help. */
@Composable
private fun Failed(section: StreamSection, loading: Boolean, vm: StreamsViewModel) = Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
    val uriHandler = LocalUriHandler.current
    Text(asSentence(section.error.orEmpty()), style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(bottom = 8.dp))
    val refused = section.group?.refused == true
    val setUp by produceState<String?>(null, section.addonUrl, refused) { value = if (refused) configurePage(section.addonUrl) else null }
    Row(horizontalArrangement = Arrangement.spacedBy(WordGap)) {
        // (The address can hold the user's keys: it is not named.)
        setUp?.let { page -> WordButton("Configure", Ph.Settings, high = 44.dp) { if (!uriHandler.openOutside(page)) vm.notice("No browser can open the page of ${section.addonName}") } }
        WordButton("Try again", Ph.Retry, enabled = !loading, high = 44.dp, onClick = vm::reload)
    }
}

/** Before something is thrown away. */
@Composable
internal fun AskFirst(question: String, yes: String, no: String, text: String? = null, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo, title = { Text(question, style = DeskText.Head) }, text = text?.let { { Text(it, style = DeskText.Body, color = Palette.TextDim) } },
    confirmButton = { TextAction(yes, Palette.Rose, onYes) }, dismissButton = { TextAction(no, Palette.TextDim, onNo) },
    containerColor = Palette.Slate, shape = RoundedCornerShape(12.dp),
)
