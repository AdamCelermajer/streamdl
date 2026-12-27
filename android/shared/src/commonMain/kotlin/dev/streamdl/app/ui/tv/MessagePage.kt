package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor

/** A page with nothing on it, and why: the window and the cat, and one thing to do. [lit]: the lamp is only out where there is no connection. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessagePage(title: String, detail: String?, actionLabel: String?, onAction: (() -> Unit)?, modifier: Modifier = Modifier, lit: Boolean = true, more: List<Pair<String, () -> Unit>> = emptyList()) = Box(modifier.fillMaxSize()) {
    val lamp by animateFloatAsState(if (lit) 1f else 0f, tween(330))
    val moves = remember { SceneMoves({ lamp }) }
    Canvas(Modifier.fillMaxSize()) { windowScene(Offset(208.dp.toPx(), 214.dp.toPx()), 3.4f.dp.toPx(), moves, lit = lamp > 0f) }
    Column(Modifier.padding(start = 420.dp, top = 194.dp, end = TvSide)) {
        Text(title, Modifier.widthIn(max = 484.dp), style = posterFor(title, poster(44, 42)), maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (detail != null) Text(asSentence(detail), Modifier.padding(top = 10.dp).widthIn(max = 380.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Read, maxLines = 6, overflow = TextOverflow.Ellipsis)
        if (actionLabel != null && onAction != null) FlowRow(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onAction, Modifier.remotePlace(rememberRemotePlace(), "action", first = true)) { Text(actionLabel, maxLines = 1) }
            more.forEach { (label, does) -> Button(does) { Text(label, maxLines = 1) } }
        }
    }
}
