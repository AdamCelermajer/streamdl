package dev.streamdl.app.ui.streams

import dev.streamdl.app.ui.downloads.downloadMenuLines
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.common.formatSpan
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.pressWithMenu
import dev.streamdl.app.ui.detail.offlineRequest
import dev.streamdl.app.ui.detail.wideTitle
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock

// One stream in the list of a computer: how sharp it is in the letters of a poster, what kind of copy it is,
// and what is spoken in it. Under the mouse it shows what its addon wrote.

/** The video that is on this computer, also without a connection. */
@Composable
internal fun SavedRow(file: OfflineFile, stoppedAt: Long, onPlay: () -> Unit) {
    val name = remember(file) { file.filePath.substringAfterLast('/').substringAfterLast('\\') }
    PanelLine(
        remember(file) { lookOf(asStream(name.substringBeforeLast('.'), file.sizeBytes), "", "") }, note = watched(stoppedAt).takeIf { stoppedAt > 0 }, done = true, label = "Play the download", menu = { emptyList() }, onClick = onPlay,
    ) { Icon(Ph.Check, contentDescription = "Downloaded", tint = Palette.TextDim, modifier = Modifier.size(24.dp)) }
}

/** A file's name, to be read like a stream's. */
internal fun asStream(name: String, size: Long) = StreamItem(
    id = name, name = null, description = name, source = StreamSource.Url(""), filename = null, sizeBytes = size, headers = emptyMap(), bingeGroup = null,
    addonUrl = "", addonName = "", kind = "", metaId = "", videoId = "", playable = true, downloadable = false,
)

private fun watched(until: Long) = if (until > 0) "You watched ${formatSpan((until + 30_000) / 1000)} of this" else "You watched this"

@Composable
internal fun StreamLine(app: AppViewModel, vm: StreamsViewModel, row: PanelRow, target: StreamsTarget, stoppedAt: Long, offline: OfflineFile?, arrowIcon: Painter, onOpenDownloads: () -> Unit) {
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
    val blocked = offline != null || items.isNotEmpty()
    val download = {
        when (arrow) {
            // One download for each video.
            is ArrowState.Idle -> if (blocked) vm.notice(if (offline != null) "This is downloaded already" else "Another stream of this is being downloaded") else {
                starting = true
                app.startDownload(stream, target.snapshot) { error ->
                    starting = false
                    if (error != null) vm.notice(error)
                }
            }
            else -> if (item != null) app.pressDownload(item.id)
        }
    }
    PanelLine(
        row.look, row.addon, note = if (last) watched(stoppedAt) else null, done = done, label = if (resolving) "Stop loading" else null, enabled = stream.playable || external != null,
        menu = {
            listOfNotNull(
                MenuLine("Watch", Ph.Play) { vm.play(stream) }.takeIf { stream.playable },
                MenuLine("Download", Ph.Download) { download() }.takeIf { !target.channel && stream.downloadable && !blocked && arrow is ArrowState.Idle },
                OtherPlayer.labelFor(stream)?.let { MenuLine(it, Ph.Outside) { vm.openElsewhere(stream) } },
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
    ) { over ->
        when {
            resolving -> CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = "Loading" }, strokeWidth = 2.dp, color = Palette.Text)
            external != null -> Icon(Ph.Outside, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(22.dp))
            target.channel || (!stream.downloadable && arrow is ArrowState.Idle) -> Unit
            else -> DeskArrow(arrow, "Download ${row.look.kind}", arrowIcon, over, menu = { downloadMenuLines(app, item) }, onClick = download)
        }
    }
}

private val KindText = DeskText.Strong.whole()
private val UnderText = DeskText.Small.whole()
private val SizeText = DeskText.Figures.whole()
private val SeedText = UnderText.copy(fontFeatureSettings = "tnum")

/** The row itself. [note]: how far it was watched. [done]: it is on this computer. [end]: what is in the place of 44 dp at its end; it gets whether the mouse is on the row. */
@Composable
private fun PanelLine(
    look: StreamLook, addon: String? = null, note: String?, done: Boolean, label: String?, menu: () -> List<MenuLine>, enabled: Boolean = true, onClick: () -> Unit, end: @Composable (over: Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val over = hovered || (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard)
    // The column grows with the size of the text.
    val larger = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val color = if (enabled) Palette.Text else Palette.TextFaint
    Row(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).pressWithMenu(menu, 8.dp, enabled = enabled, label = label, source = source, onClick = onClick).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            look.quality, style = if (look.sharp) DeskText.Quality else DeskText.Quality.copy(fontWeight = FontWeight.Medium), color = if (look.sharp) color else Palette.TextFaint,
            maxLines = 1, softWrap = false, modifier = Modifier.width((if (wideTitle()) 92.dp else 80.dp) * larger),
        )
        Column(Modifier.weight(1f)) {
            Text(look.kind, style = KindText, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val written = (if (over) look.all else look.written).takeIf { it.isNotEmpty() && (over || (note == null && look.under == null)) }
            var cut by remember(look) { mutableStateOf(false) }
            val under = written ?: note ?: look.under
            if (under != null) Text(
                buildAnnotatedString {
                    append(under)
                    if (addon != null && !over) withStyle(SpanStyle(color = Palette.TextFaint)) { append("   $addon") }
                },
                style = UnderText, color = if (written == null && note != null) Palette.Lamp else Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                onTextLayout = { cut = written != null && it.hasVisualOverflow },
            )
            if (cut) Hint(look.all, over, lines = 6)
        }
        val ready = look.ready == true
        if (look.size != null || look.seeders != null || done || ready) Column(Modifier.padding(start = 12.dp, end = 18.dp), horizontalAlignment = Alignment.End) {
            look.size?.let { Text(it, style = SizeText, color = color, maxLines = 1) }
            if (done) Text("Downloaded", style = UnderText, color = color, maxLines = 1)
            else if (ready) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Ph.Bolt, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
                Text("Ready", style = UnderText, color = color, maxLines = 1)
            } else look.seeders?.let { Text(if (it == 1) "1 seeder" else "$it seeders", style = SeedText, color = Palette.TextFaint, maxLines = 1) }
        }
        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) { end(over) }
    }
}

/**
 * The download button of a row: starts it, shows how far it is, and under the mouse what a click does
 * then. [name]: what is downloaded, "Download [name]". [icon]: the arrow, one for all rows. [over]: the
 * mouse is on the row. [menu]: for the mouse's right button.
 */
@Composable
internal fun DeskArrow(arrow: ArrowState, name: String, icon: Painter, over: Boolean, menu: () -> List<MenuLine>, onClick: () -> Unit) {
    if (arrow is ArrowState.Done) return Icon(Ph.Check, contentDescription = "Downloaded", tint = Palette.TextDim, modifier = Modifier.size(24.dp))
    if (arrow is ArrowState.Starting) return CircularProgressIndicator(Modifier.size(20.dp).semantics { contentDescription = name }, color = Palette.Text, strokeWidth = 2.dp)
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val on = hovered || (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard)
    Box(Modifier.size(44.dp).pressWithMenu(menu, 8.dp, source = source, onClick = onClick).semantics { contentDescription = said(arrow) ?: name }, contentAlignment = Alignment.Center) {
        when (arrow) {
            is ArrowState.Running -> {
                Ring(arrow.progress, Palette.Text, 24.dp)
                if (on) Icon(Ph.Pause, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(11.dp))
            }
            is ArrowState.Paused -> {
                Ring(arrow.progress, Palette.TextDim, 24.dp)
                Icon(if (on) Ph.Play else Ph.Pause, contentDescription = null, tint = if (on) Palette.Text else Palette.TextDim, modifier = Modifier.size(11.dp))
            }
            is ArrowState.Queued -> if (on) Icon(Ph.Pause, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(16.dp)) else Icon(Ph.Clock, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(22.dp))
            is ArrowState.Failed -> Icon(Ph.Retry, contentDescription = null, tint = Palette.Rose, modifier = Modifier.size(22.dp))
            else -> Icon(icon, contentDescription = null, tint = if (over) Palette.Text else Palette.TextDim, modifier = Modifier.size(24.dp))
        }
    }
}

private fun said(arrow: ArrowState): String? = when (arrow) {
    is ArrowState.Running -> "Downloading, ${(arrow.progress * 100).toInt()}%. Pause the download"
    is ArrowState.Paused -> "Paused, ${(arrow.progress * 100).toInt()}%. Resume the download"
    is ArrowState.Queued -> "Waiting. Pause the download"
    is ArrowState.Failed -> "Failed. Retry the download"
    else -> null
}
