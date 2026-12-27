package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.TvTab
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.placeLine
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import kotlin.time.Clock
import kotlinx.coroutines.delay

/** How much of a page's top the menu takes. */
val BarHeight = 76.dp

/** A place the menu leads to. [note]: beside its name, as the number of downloads that are running. [icon]: in place of the name. */
class BarPlace(val label: String, val here: Boolean, val note: String? = null, val icon: ImageVector? = null, val go: () -> Unit)

/** The time as this television writes it. */
fun clockAt(millis: Long): String = Platform.current.clock(millis)

/** What time it is, and it goes on. */
@Composable
fun ClockText(modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = Clock.System.now().toEpochMilliseconds()
            delay(60_000 - now % 60_000 + 20)
        }
    }
    Text(clockAt(now), modifier, style = poster(24, 24, 500), maxLines = 1, softWrap = false)
}

/** The menu: one line of words above the page, over the picture. [ends]: as signs, at the other side. */
@Composable
fun TvBar(places: List<BarPlace>, ends: List<BarPlace>, shown: Boolean, modifier: Modifier = Modifier) {
    val here = remember { FocusRequester() }
    val there by animateFloatAsState(if (shown) 1f else 0f, tween(180))
    Box(modifier.fillMaxWidth().height(BarHeight)) {
        // From the page the remote comes to where it is, not to what happens to be above it.
        Row(
            Modifier.graphicsLayer { alpha = there }.fillMaxWidth().padding(start = TvSide - 12.dp, end = TvSide - 2.dp, top = 20.dp).height(40.dp)
                .focusProperties {
                    onEnter = { if (shown) runCatching { here.requestFocus() } else cancelFocusChange() }
                }.focusGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) { places.forEach { Place(it, here) } }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { ends.forEach { Sign(it, here) } }
            ClockText(Modifier.padding(start = 18.dp, end = 18.dp))
            Mark(32.dp)
        }
        // Lower down on a page only the time is left, at the edge. The two are never seen together.
        val alone by animateFloatAsState(if (shown) 0f else 1f, if (shown) tween(90) else tween(200, delayMillis = 150))
        ClockText(Modifier.align(Alignment.TopEnd).padding(end = TvSide, top = 28.dp).graphicsLayer { alpha = alone })
    }
}

@Composable
private fun Place(place: BarPlace, here: FocusRequester) {
    val touches = remember { MutableInteractionSource() }
    TvTab(
        place.here, touches,
        (if (place.here) Modifier.focusRequester(here) else Modifier).semantics { selected = place.here }.clickable(touches, null, role = Role.Tab, onClick = place.go),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight(if (place.here) 600 else 500)), corner = 17.dp, rest = Stage.Paper.copy(alpha = 0.78f),
    ) {
        Text(place.label, maxLines = 1, softWrap = false)
        if (place.note != null) Text(place.note, color = shade(Stage.Lamp), maxLines = 1)
    }
}

@Composable
private fun Sign(place: BarPlace, here: FocusRequester) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Box(
        (if (place.here) Modifier.focusRequester(here) else Modifier).semantics { selected = place.here }.size(40.dp).lit(on, corner = 20.dp)
            .drawBehind { if (place.here && !on) translate(top = (-3).dp.toPx()) { placeLine() } }.clickable(touches, null, role = Role.Tab, onClickLabel = place.label, onClick = place.go),
        contentAlignment = Alignment.Center,
    ) { Lit(on) { Icon(place.icon!!, place.label, Modifier.size(24.dp), tint = shade(if (place.here) Stage.Paper else Stage.Paper.copy(alpha = 0.9f))) } }
}
