package dev.streamdl.app.desktop.player

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** How high a [Bar] is for the mouse; its line is thin. */
internal val BarHeight = 20.dp

/** The part of a bar that is still to come, and what is loaded of it. */
private val Empty = Palette.Text.copy(alpha = 0.23f)
private val Loaded = Palette.Text.copy(alpha = 0.36f)

/**
 * A line to set something with the mouse. All values are 0..1. [onMove]: while it is dragged; [onDone]:
 * where it was let go. [label]: what a place on it is called, shown over the mouse. [knob]: also while the
 * mouse is elsewhere.
 */
@Composable
internal fun Bar(
    value: () -> Float,
    name: String,
    label: (Float) -> String,
    modifier: Modifier = Modifier,
    color: Color = Palette.Amber,
    knob: Boolean = true,
    loaded: () -> Float = { 0f },
    onMove: (Float) -> Unit = {},
    onDone: (Float) -> Unit = {},
    onHeld: (Boolean) -> Unit = {},
) {
    var under by remember { mutableStateOf<Float?>(null) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    val hold by rememberUpdatedState(onHeld)
    Box(
        modifier.height(BarHeight).handOverLink()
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
                val thick = 4.dp.toPx()
                val top = (size.height - thick) / 2
                val round = CornerRadius(thick / 2)
                val now = (dragged ?: value()).coerceIn(0f, 1f)
                fun part(to: Float, color: Color) = drawRoundRect(color, Offset(0f, top), Size(size.width * to, thick), round)
                part(1f, Empty)
                loaded().let { if (it > now) part(it.coerceAtMost(1f), Loaded) }
                part(now, color)
                val mouse = under
                if (mouse != null && dragged == null) {
                    drawRect(Palette.Text, Offset(size.width * mouse - 1.dp.toPx(), size.height / 2 - 5.dp.toPx()), Size(2.dp.toPx(), 10.dp.toPx()))
                }
                if (knob || mouse != null || dragged != null) drawCircle(color, 7.dp.toPx(), Offset(size.width * now, size.height / 2))
            },
        )
        (dragged ?: under)?.let { at -> Above(label(at), at = at, gap = 0.dp) }
    }
}

/** [text] over what it is in: over the place [at] of its width, and never out of the window. */
@Composable
private fun BoxScope.Above(text: String, at: Float, gap: Dp) {
    Text(
        text, style = DeskText.Figures, color = Palette.Text, maxLines = 1, softWrap = false,
        modifier = Modifier.matchParentSize()
            .layout { measurable, room ->
                val words = measurable.measure(Constraints())
                layout(room.maxWidth, room.maxHeight) {
                    val edge = 6.dp.roundToPx()
                    val left = coordinates?.positionInRoot()?.x?.roundToInt() ?: 0
                    val window = coordinates?.findRootCoordinates()?.size?.width ?: room.maxWidth
                    val x = left + (at * room.maxWidth - words.width / 2f).roundToInt()
                    words.place(x.coerceIn(edge, maxOf(edge, window - words.width - edge)) - left, -words.height - gap.roundToPx())
                }
            }
            .background(Palette.Night.copy(alpha = 0.94f), RoundedCornerShape(5.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Something to press in the bar. Its [name] is said by a screen reader, and stands above it under the mouse. [on]: its menu is open. */
@Composable
internal fun BarPress(name: String, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(modifier, propagateMinConstraints = true) {
        Box(
            Modifier.height(36.dp).handOverLink().press(source = source, onClick = onClick).background(if (on) Lit else Color.Transparent).semantics { contentDescription = name },
            propagateMinConstraints = true, contentAlignment = Alignment.Center,
        ) { Box(contentAlignment = Alignment.Center, content = content) }
        if (!on) NameAbove(name, source)
    }
}

private val Lit = Color(0x2BF5F1EB)

@Composable
internal fun BarButton(icon: ImageVector, name: String, width: Dp, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit) {
    BarPress(name, modifier.width(width), on, onClick) { Icon(icon, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(22.dp)) }
}

/** After a moment. */
@Composable
private fun BoxScope.NameAbove(name: String, source: InteractionSource) {
    val over by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val wanted = over || (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard)
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(wanted) {
        if (wanted) delay(500)
        shown = wanted
    }
    if (shown) Above(name, at = 0.5f, gap = 6.dp)
}
