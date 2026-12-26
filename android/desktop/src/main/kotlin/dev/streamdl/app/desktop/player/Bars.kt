package dev.streamdl.app.desktop.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Palette

/**
 * A bar to set something with the mouse: thin, and thicker under it. All values are 0..1.
 * [onMove]: while it is dragged; [onDone]: where it was let go. [label]: what a place on it is
 * called, shown over the mouse.
 */
@Composable
internal fun Bar(
    value: () -> Float,
    name: String,
    modifier: Modifier = Modifier,
    loaded: () -> Float = { 0f },
    onMove: (Float) -> Unit = {},
    onDone: (Float) -> Unit = {},
    onHeld: (Boolean) -> Unit = {},
    label: ((Float) -> String)? = null,
) {
    var under by remember { mutableStateOf<Float?>(null) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    val hold by rememberUpdatedState(onHeld)
    BoxWithConstraints(
        modifier.height(28.dp)
            .semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(value(), 0f..1f)
                setProgress {
                    done(it.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.first()
                        val at = (change.position.x / size.width).coerceIn(0f, 1f)
                        when (event.type) {
                            PointerEventType.Exit -> under = null
                            PointerEventType.Press -> {
                                dragged = at
                                hold(true)
                                move(at)
                            }
                            PointerEventType.Release -> if (dragged != null) {
                                dragged = null
                                hold(false)
                                done(at)
                            }
                            PointerEventType.Enter, PointerEventType.Move -> {
                                under = at
                                if (dragged != null) {
                                    dragged = at
                                    move(at)
                                }
                            }
                            else -> continue
                        }
                        change.consume()
                    }
                }
            },
    ) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                val over = under != null || dragged != null
                val thick = (if (over) 6.dp else 4.dp).toPx()
                val top = (size.height - thick) / 2
                val round = CornerRadius(thick / 2)
                val now = dragged ?: value()
                fun part(to: Float, color: Color) = drawRoundRect(color, Offset(0f, top), Size(size.width * to, thick), round)
                part(1f, Color.White.copy(alpha = 0.25f))
                loaded().let { if (it > now) part(it.coerceAtMost(1f), Color.White.copy(alpha = 0.35f)) }
                part(now.coerceIn(0f, 1f), Palette.Amber)
                if (over) drawCircle(Palette.Amber, 7.dp.toPx(), Offset(size.width * now.coerceIn(0f, 1f), size.height / 2))
            },
        )
        val at = dragged ?: under
        if (label != null && at != null) {
            Text(
                label(at), style = MaterialTheme.typography.labelMedium, color = Color.White,
                modifier = Modifier
                    // Over the bar, in the middle of the mouse, and never out of the window.
                    .layout { measurable, room ->
                        val words = measurable.measure(room.copy(minWidth = 0, minHeight = 0))
                        layout(0, 0) {
                            words.place((at * room.maxWidth - words.width / 2f).toInt().coerceIn(0, maxOf(0, room.maxWidth - words.width)), -words.height - 2.dp.roundToPx())
                        }
                    }
                    .background(Palette.Night.copy(alpha = 0.9f), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}
