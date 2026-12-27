package dev.streamdl.app.ui.listen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.live.ListenState
import dev.streamdl.app.live.Listening
import dev.streamdl.app.live.clockText
import dev.streamdl.app.player.LiveTag
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.player.speedLabel
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LogoTile
import dev.streamdl.app.ui.common.SheetTop
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.sheetHandle
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Replay10
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.poster

private const val STEP_MS = 10_000L

/** Speech is listened to faster, hardly ever slower. */
private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

/** The screen of what is listened to: its logo, its name, the song, and what can be done. Closed, the sound goes on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenSheet(now: ListenState, listening: Listening, onClose: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = !onTv,
        dragHandle = sheetHandle(),
        containerColor = Palette.Night,
        contentColor = Palette.Text,
    ) {
        SheetTop()
        ListenContent(now, listening, onClose)
    }
}

@Composable
internal fun ListenContent(now: ListenState, listening: Listening, onClose: () -> Unit) {
    val window = windowDp()
    val page = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
    // A phone on its side: the logo next to the rest.
    if (window.landscape && window.height < 480) {
        Row(page, horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(now, 170.dp)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Words(now); Controls(now, listening, onClose) }
        }
    } else {
        Column(page, horizontalAlignment = Alignment.CenterHorizontally) {
            Logo(now, 220.dp)
            Words(now)
            Controls(now, listening, onClose)
        }
    }
}

@Composable
private fun Logo(now: ListenState, size: Dp) =
    Artwork(now.request.poster, now.request.title, Modifier.size(size).clip(MaterialTheme.shapes.large), contentScale = ContentScale.Fit, tile = LogoTile)

/** The song in large, if the station names it, else the station. */
@Composable
private fun Words(now: ListenState) {
    val song = now.song.takeIf { now.error == null }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (now.live && now.error == null) LiveTag(modifier = Modifier.padding(bottom = 4.dp))
        Text(
            song?.title ?: now.request.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        (if (song != null) song.artist else now.request.subtitle)?.let {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (song != null) Text(now.request.title, style = MaterialTheme.typography.bodyMedium, color = Palette.TextFaint, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (now.reconnecting) Text("Reconnecting", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(now: ListenState, listening: Listening, onClose: () -> Unit) {
    val error = now.error
    if (error != null) {
        Text(
            error, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp, bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), itemVerticalAlignment = Alignment.CenterVertically) {
            Button(onClick = listening::retry) { Text("Try again") }
            if (now.request.stream != null) {
                OutlinedButton(
                    onClick = {
                        val request = now.request
                        onClose()
                        listening.stop()
                        PlayerLauncher.requestOtherStreams(request)
                    },
                ) { Text("Other streams") }
            }
            TextButton(onClick = listening::stop) { Text("Close") }
        }
        return
    }
    val withEnd = !now.live && now.durationMs > 0
    if (withEnd) SeekBar(now, listening)
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        if (withEnd) {
            IconButton(onClick = { listening.seekTo((now.positionMs - STEP_MS).coerceAtLeast(0)) }, Modifier.size(56.dp)) {
                Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 seconds", Modifier.size(32.dp))
            }
        }
        Box(contentAlignment = Alignment.Center) {
            FilledIconButton(onClick = if (now.playing) listening::pause else listening::resume, Modifier.size(72.dp)) {
                Icon(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = if (now.playing) "Pause" else "Play", Modifier.size(40.dp))
            }
            if (now.isWaiting()) CircularProgressIndicator(Modifier.size(84.dp), color = Palette.Amber, strokeWidth = 3.dp)
        }
        if (withEnd) {
            IconButton(onClick = { listening.seekTo((now.positionMs + STEP_MS).coerceAtMost(now.durationMs)) }, Modifier.size(56.dp)) {
                Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds", Modifier.size(32.dp))
            }
        }
    }
    if (withEnd) {
        FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            for (speed in SPEEDS) {
                FilterChip(
                    selected = speed == now.speed, onClick = { listening.setSpeed(speed) }, label = { Text(speedLabel(speed)) }, colors = amberChip(),
                    modifier = Modifier.semantics { contentDescription = "Speed ${speedLabel(speed)}" },
                )
            }
        }
    }
    TextButton(onClick = listening::stop, Modifier.padding(top = 12.dp)) { Text("Stop") }
}

@Composable
private fun SeekBar(now: ListenState, listening: Listening) {
    // While the finger is on it, it stays there.
    var held by remember { mutableStateOf<Float?>(null) }
    val length = now.durationMs.toFloat()
    val at = (held ?: now.positionMs.toFloat()).coerceIn(0f, length)
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Slider(
            value = at, valueRange = 0f..length,
            onValueChange = { held = it },
            onValueChangeFinished = {
                held?.let { listening.seekTo(it.toLong()) }
                held = null
            },
            colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber),
            modifier = Modifier.semantics {
                contentDescription = "Position"
                stateDescription = "${clockText(at.toLong())} of ${clockText(now.durationMs)}"
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clockText(at.toLong()), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Text(clockText(now.durationMs), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        }
    }
}
