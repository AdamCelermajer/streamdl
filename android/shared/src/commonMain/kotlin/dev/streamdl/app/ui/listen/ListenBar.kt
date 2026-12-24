package dev.streamdl.app.ui.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.live.ListenState
import dev.streamdl.app.live.Listening
import dev.streamdl.app.live.line
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LogoTile
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.theme.Palette
import androidx.compose.ui.layout.ContentScale

/**
 * What is being listened to, at the lower end of every page, above the app's own [bar]: a tap
 * opens its screen ([ListenSheet]), which also opens by itself when something was just started.
 * While nothing is, there is the [bar] and nothing else. [atTheEdge]: there is no [bar] on this
 * page, so this one keeps clear of the system's.
 */
fun belowListenBar(atTheEdge: Boolean, bar: @Composable () -> Unit): @Composable () -> Unit = {
    val listening = Platform.current.listening
    val now = listening?.state?.collectAsStateWithLifecycle()?.value
    if (now == null) bar() else Column {
        ListenBar(now, listening, atTheEdge)
        bar()
    }
}

@Composable
private fun ListenBar(now: ListenState, listening: Listening, atTheEdge: Boolean) {
    val wanted by listening.screenRequest.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wanted) {
        if (wanted) {
            open = true
            listening.screenShown()
        }
    }
    Bar(now, listening, atTheEdge, onOpen = { open = true })
    if (open) ListenSheet(now, listening, onClose = { open = false })
}

@Composable
private fun Bar(now: ListenState, listening: Listening, atTheEdge: Boolean, onOpen: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Palette.Slate).then(if (atTheEdge) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier)) {
        if (!now.live && now.durationMs > 0) ThinProgress(now.positionMs.toFloat() / now.durationMs, height = 2.dp) else HorizontalDivider(color = Palette.Line)
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(onClickLabel = "Open", onClick = onOpen).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Artwork(
                    now.request.poster, now.request.title, Modifier.size(44.dp).clip(MaterialTheme.shapes.extraSmall),
                    showTitle = false, contentScale = ContentScale.Fit, tile = LogoTile,
                )
                Column(Modifier.weight(1f)) {
                    Text(now.request.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val line = now.line()
                    if (line.isNotEmpty()) {
                        Text(
                            line, style = MaterialTheme.typography.bodySmall, color = if (now.error != null) Palette.Rose else Palette.TextDim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            PlayButton(now, listening)
            IconButton(onClick = listening::stop) { Icon(Icons.Rounded.Close, contentDescription = "Stop", tint = Palette.TextDim) }
        }
    }
}

@Composable
private fun PlayButton(now: ListenState, listening: Listening) = Box(contentAlignment = Alignment.Center) {
    if (now.isWaiting()) CircularProgressIndicator(Modifier.size(38.dp), color = Palette.Amber, strokeWidth = 2.dp)
    when {
        now.error != null -> IconButton(onClick = listening::retry) { Icon(Icons.Rounded.Refresh, contentDescription = "Try again") }
        now.playing -> IconButton(onClick = listening::pause) { Icon(Icons.Rounded.Pause, contentDescription = "Pause") }
        else -> IconButton(onClick = listening::resume) { Icon(Icons.Rounded.PlayArrow, contentDescription = "Play") }
    }
}

/** It is to be heard, and is not yet. */
internal fun ListenState.isWaiting(): Boolean = error == null && playing && (loading || reconnecting)
