package dev.streamdl.app.ui.streams

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.RemotePlace
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.placeOf
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.tv.TvStrip
import dev.streamdl.app.ui.tv.pressed
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop

/** One line of the list of versions on a television, and what can be done with it. */
internal class Version(
    val stream: StreamItem, val addon: String, val words: StreamWords, val arrow: ArrowState, val downloads: Boolean, val whyNot: String?, val last: Boolean, val resolving: Boolean,
    val onPlay: () -> Unit, val onDownload: () -> Unit, /** What its download can do, in the menu. */ val choices: List<RowAction>, val elsewhere: RowAction?, val onRest: () -> Unit,
)

/** Who stays on a line for so long is not only passing by. */
private const val REST_MS = 700L

/** Something to know before choosing: that it is on the device already, that it is being fetched. */
internal class VersionNote(val sign: String?, val icon: ImageVector, val title: String, val detail: String, val onClick: (() -> Unit)?, val actions: List<RowAction>)

/** Nothing to choose from, and what can be done about it. */
internal class NoVersions(val title: String, val detail: String?, val actions: List<Pair<String, () -> Unit>>)

/** The versions of a film or an episode, beside its picture: how sharp, whose, how large, in columns that never move. */
@Composable
internal fun ColumnScope.TvVersions(
    title: String, choices: List<AddonChoice>, chosen: String?, onChoose: (String?) -> Unit, notice: String?, note: VersionNote?, none: NoVersions?,
    rows: List<Pair<StreamSection, StreamItem>>, versionOf: @Composable (StreamSection, StreamItem) -> Version, asking: String?, list: LazyListState, remote: RemotePlace, first: String?,
) {
    Text(title, Modifier.padding(start = 18.dp, top = 44.dp), style = MaterialTheme.typography.headlineMedium, maxLines = 1)
    val addons = choices.filter { it.enabled }
    if (addons.isNotEmpty()) TvStrip(addons, { it.label }, { it.key == chosen }, { onChoose(it.key) }, Modifier.padding(start = 6.dp, top = 6.dp))
    if (notice != null) Text(notice, Modifier.padding(start = 18.dp, top = 14.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Paper, maxLines = 3, overflow = TextOverflow.Ellipsis)
    // One line above the one the remote is on, and one below it.
    FromTop(76.dp) {
        LazyColumn(Modifier.padding(top = 16.dp).weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (note != null) item(key = "note") { NoteRow(note) }
            if (none != null) item(key = "none") {
                Column(Modifier.padding(start = 18.dp, top = 8.dp, end = 18.dp)) {
                    Text(none.title, style = MaterialTheme.typography.titleLarge)
                    if (none.detail != null) Text(none.detail, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Read)
                    if (none.actions.isNotEmpty()) Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        none.actions.forEach { (label, onClick) -> Button(onClick) { Text(label) } }
                    }
                }
            }
            items(rows, key = { (section, stream) -> "s:${section.key}:${stream.id}" }, contentType = { "version" }) { (section, stream) ->
                val key = "s:${section.key}:${stream.id}"
                VersionRow(versionOf(section, stream), Modifier.remotePlace(remote, key, first = key == first))
            }
            if (asking != null) item(key = "asking") { Asking(asking, if (rows.isEmpty()) 4 else 0) }
        }
    }
}

@Composable
private fun Asking(text: String, blanks: Int) = Column(Modifier.pulse(rememberPulse()).loading(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(text, Modifier.padding(start = 18.dp, top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Mid)
    repeat(blanks) { Blank(Modifier.fillMaxWidth().height(60.dp)) }
}

@Composable
private fun NoteRow(note: VersionNote) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    val menu = rememberRowMenu(note.actions, note.title)
    Row(
        Modifier.fillMaxWidth().height(60.dp).lit(on, Stage.Rest).pressed(touches, menu) { note.onClick?.invoke() ?: menu.show() }.padding(start = 18.dp, end = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Box(Modifier.width(86.dp)) {
                if (note.sign != null) Text(sharpWords(note.sign), style = poster(28, 28), maxLines = 1) else Icon(note.icon, null, Modifier.size(26.dp), tint = shade(Stage.Lamp))
            }
            Column(Modifier.weight(1f)) {
                Text(note.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(note.detail, style = MaterialTheme.typography.bodySmall, color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (note.onClick != null) House.play else House.more, null, Modifier.size(20.dp))
        }
        RowMenuPopup(menu)
    }
}

/** How sharp a stream is, as the addon says it in its many words. */
private val Sharpness = Regex("""\b(2160p|4k|uhd|1440p|1080p|720p|576p|480p|360p|240p)\b""", RegexOption.IGNORE_CASE)
private val HowLarge = Regex("""\b\d+(?:[.,]\d+)?\s?[KMGT]i?B\b""", RegexOption.IGNORE_CASE)

/** Addons draw little pictures before their facts. What they are of can be read without them. */
private fun plain(line: String): String = line.map { if (it.isSurrogate() || it in '\u2300'..'\u23FF' || it in '\u2600'..'\u27BF' || it in '\u2B00'..'\u2BFF' || it == '\uFE0F' || it == '\u200D') ' ' else it }.joinToString("").replace(Regex("\\s{2,}"), "  ").trim()

/** "Big.Buck.Bunny.2008.1080p.WEB-DL.mkv" with its words apart. */
internal fun asWords(line: String): String =
    if (' ' in line || line.count { it == '.' || it == '_' } < 3) line else line.replace(Regex("\\.(mkv|mp4|avi|ts|webm)$", RegexOption.IGNORE_CASE), "").replace('.', ' ').replace('_', ' ')

/** "1080" large and its "p" small. (A percent sign is hard to read in the narrow face.) */
@Composable
private fun sharpWords(sharp: String): AnnotatedString = buildAnnotatedString {
    append(sharp.removeSuffix("p").removeSuffix("%"))
    if (sharp.endsWith("%")) withStyle(MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp).toSpanStyle()) { append("\u2009%") }
    if (sharp.endsWith("p")) withStyle(SpanStyle(fontSize = 20.sp)) { append("p") }
}

@Composable
private fun VersionRow(version: Version, modifier: Modifier) {
    val stream = version.stream
    val touches = remember { MutableInteractionSource() }
    val circle = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    val onCircle = circle.hasRemote()
    val rests by rememberUpdatedState(version.onRest)
    LaunchedEffect(on) {
        if (on) {
            delay(REST_MS)
            rests()
        }
    }
    val (row, arrow) = remember { FocusRequester.createRefs() }
    val external = stream.source as? StreamSource.External
    val all = remember(stream) { listOfNotNull(stream.name, stream.description, stream.filename).joinToString(" ") }
    val sharp = remember(all) { Sharpness.find(all)?.value?.lowercase()?.let { if (it == "2160p" || it == "4k" || it == "uhd") "4K" else it } }
    val size = remember(all) { stream.sizeBytes?.takeIf { it > 0 }?.let(::formatBytes) ?: HowLarge.find(all)?.value }
    val lines = remember(version.words) {
        listOf(version.words.title, version.words.body, version.words.facts).flatMap { it.lines() }.map(::plain).filter { it.isNotEmpty() && !it.equals(sharp, ignoreCase = true) && !it.equals(size, ignoreCase = true) }.map(::asWords)
    }
    val name = lines.firstOrNull() ?: stream.filename?.takeIf { it.isNotBlank() }?.let(::asWords) ?: if (external != null) placeOf(external.url) else if (stream.source is StreamSource.Torrent) "Torrent" else "Direct stream"
    val more = remember(lines, version) { (listOf(version.addon) + lines.drop(1) + listOfNotNull((stream.source as? StreamSource.Unsupported)?.reason)).filter { it.isNotBlank() }.joinToString("   ") }
    val can = stream.playable || external != null
    val fetches = version.downloads && external == null
    val menu = rememberRowMenu(
        listOfNotNull(
            if (can) RowAction(if (external != null) "Open" else "Play", icon = if (external != null) House.external else House.play, run = version.onPlay) else null,
            if (fetches && version.whyNot == null && version.arrow is ArrowState.Idle) RowAction("Download", icon = House.download, run = version.onDownload) else null,
            version.elsewhere,
        ) + if (fetches) version.choices else emptyList(),
        listOfNotNull(sharp, version.addon).joinToString("  "), listOfNotNull(stream.filename?.takeIf { it.isNotBlank() }),
    )
    Box(Modifier.fillMaxWidth().height(60.dp)) {
        Row(
            modifier.matchParentSize().focusRequester(row).alpha(if (can) 1f else 0.5f).lit(on, if (onCircle) Stage.Rest else Color.Transparent)
                .onPreviewKeyEvent { fetches && it.key == Key.DirectionRight && it.type == KeyEventType.KeyDown && runCatching { arrow.requestFocus() }.isSuccess }
                .pressed(touches, menu, version.words.play) { if (can) version.onPlay() }.semantics { contentDescription = version.words.play }.padding(start = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Lit(on) {
                Box(Modifier.width(86.dp)) {
                    if (version.resolving) Icon(House.play, "Starting", Modifier.size(28.dp).pulse(rememberPulse()), tint = shade(Stage.Lamp))
                    else Text(sharpWords(sharp ?: if (external != null) "Web" else "Play"), style = poster(34, 34), maxLines = 1, softWrap = false)
                }
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(more, style = MaterialTheme.typography.bodySmall, color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val note = if (version.last) "Last played" else if (external != null) placeOf(external.url).replaceFirstChar { it.uppercaseChar() } else null
                Column(Modifier.padding(start = 14.dp, end = if (external != null) 14.dp else 66.dp).widthIn(max = 130.dp), horizontalAlignment = Alignment.End) {
                    if (size != null) Text(size, style = MaterialTheme.typography.labelMedium, color = shade(Value), maxLines = 1)
                    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = if (version.last) shade(Stage.Lamp) else if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (external != null) Icon(House.external, null, Modifier.padding(end = 22.dp).size(20.dp), tint = shade(Stage.Mid))
            }
        }
        if (fetches && (on || onCircle || version.arrow !is ArrowState.Idle)) Circle(
            version, on, onCircle, circle,
            Modifier.align(Alignment.CenterEnd).padding(end = 14.dp).focusRequester(arrow).onPreviewKeyEvent { it.key == Key.DirectionLeft && it.type == KeyEventType.KeyDown && runCatching { row.requestFocus() }.isSuccess },
        )
        RowMenuPopup(menu)
    }
}

private val Value = Color(0xFFD8D0C5)

/** The download of a version: how far it is, and what OK does with it. */
@Composable
private fun Circle(version: Version, inLight: Boolean, on: Boolean, touches: MutableInteractionSource, modifier: Modifier) {
    val arrow = version.arrow
    val can = when (arrow) {
        is ArrowState.Idle -> version.whyNot == null
        is ArrowState.Starting, is ArrowState.Done -> false
        else -> true
    }
    val spoken = when (arrow) {
        is ArrowState.Idle -> listOfNotNull("Download ${version.words.spoken}", version.whyNot).joinToString(". ")
        is ArrowState.Starting -> "Starting the download"
        is ArrowState.Queued -> "Waiting. Pause the download"
        is ArrowState.Running -> "Downloading, ${(arrow.progress * 100).toInt()} percent. Pause the download"
        is ArrowState.Paused -> "Paused. Resume the download"
        is ArrowState.Failed -> "Failed. Retry the download"
        is ArrowState.Done -> "Downloaded"
    }
    val color = if (on || inLight) Stage.Ink else Stage.Lamp
    Box(
        modifier.size(36.dp).lit(on, if (inLight) Stage.Ink.copy(alpha = 0.14f) else Color.Transparent, 18.dp).clickable(touches, null, role = Role.Button, onClickLabel = spoken) { if (can) version.onDownload() }
            .semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        when (arrow) {
            is ArrowState.Running -> {
                Ring(arrow.progress, color, 30.dp)
                Text("${(arrow.progress * 100).toInt()}", style = poster(16, 16, 700), color = color, maxLines = 1)
            }
            is ArrowState.Paused -> {
                Ring(arrow.progress, color, 30.dp)
                Icon(House.pause, null, Modifier.size(14.dp), tint = color)
            }
            else -> Icon(
                when (arrow) {
                    is ArrowState.Starting, is ArrowState.Queued -> House.clock
                    is ArrowState.Failed -> House.retry
                    is ArrowState.Done -> House.check
                    else -> House.download
                },
                null, Modifier.size(20.dp).alpha(if (arrow is ArrowState.Idle && !can) 0.4f else 1f), tint = color,
            )
        }
    }
}
