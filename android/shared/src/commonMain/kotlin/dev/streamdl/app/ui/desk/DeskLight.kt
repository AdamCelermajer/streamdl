package dev.streamdl.app.ui.desk

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalRippleThemeConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/** How what can be clicked answers to the mouse and the keys: a little light under the mouse, a ring where the keys are. */
@Composable
internal fun DeskLights(content: @Composable () -> Unit) {
    // The ring is for the keys only: a click takes the focus too.
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    CompositionLocalProvider(
        LocalIndication provides DeskLight(),
        // Material's own buttons and chips.
        LocalRippleThemeConfiguration provides RippleDefaults.InsetFocusRingThemeConfiguration,
        LocalRippleConfiguration provides if (keys) Ring else NoRing,
        content = content,
    )
}

private val Ring = RippleConfiguration(focus = RippleConfiguration.Focus.InsetRing(outerStrokeColor = Palette.Amber, innerStrokeColor = Palette.Ink))
private val NoRing = RippleConfiguration(focus = RippleConfiguration.Focus.InsetRing(outerStrokeColor = Color.Transparent, innerStrokeColor = Color.Transparent))

/** [round]: the corners of what it is on, for the ring; null: after its size. */
internal data class DeskLight(private val round: Dp? = null) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = LightNode(interactionSource, round)
}

private class LightNode(private val interactions: InteractionSource, private val corners: Dp?) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val light = Animatable(0f)
    private val focuses = ArrayList<FocusInteraction.Focus>()
    private var hovers = 0
    private var presses = 0

    override fun onAttach() {
        coroutineScope.launch {
            interactions.interactions.collect { now ->
                when (now) {
                    is HoverInteraction.Enter -> hovers++
                    is HoverInteraction.Exit -> hovers--
                    is PressInteraction.Press -> presses++
                    is PressInteraction.Release, is PressInteraction.Cancel -> presses--
                    is FocusInteraction.Focus -> focuses += now
                    is FocusInteraction.Unfocus -> focuses -= now.focus
                }
                val to = if (presses > 0) 0.13f else if (hovers > 0) 0.07f else 0f
                if (to != light.targetValue) launch { light.animateTo(to, tween(if (to > 0f) 90 else 160)) } else invalidateDraw()
            }
        }
    }

    override fun onDetach() {
        hovers = 0
        presses = 0
        focuses.clear()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (light.value > 0f) drawRect(Color.White, alpha = light.value)
        if (focuses.isEmpty() || currentValueOf(LocalInputModeManager).inputMode != InputMode.Keyboard) return
        val line = 2.dp.toPx()
        // Small things are round or nearly so; a row is not, however narrow the window.
        val round = corners?.toPx() ?: if (size.height <= 56.dp.toPx() && size.width <= size.height * 3.5f) size.minDimension / 2 else 10.dp.toPx()
        drawRoundRect(
            Palette.Amber, topLeft = Offset(line / 2, line / 2), size = Size(size.width - line, size.height - line),
            cornerRadius = CornerRadius(round - line / 2), style = Stroke(line),
        )
        // And a dark one inside: on something white the other is not seen.
        drawRoundRect(
            Palette.Ink, topLeft = Offset(line * 1.5f, line * 1.5f), size = Size(size.width - 3 * line, size.height - 3 * line),
            cornerRadius = CornerRadius((round - line * 1.5f).coerceAtLeast(0f)), style = Stroke(line),
        )
    }
}

/**
 * Something clicked as a whole that lights up in one part only: a poster with its name. By touch
 * the light is on all of it, as on any row.
 */
@Stable
class PartLight internal constructor(internal val source: MutableInteractionSource?, internal val indication: Indication?)

@Composable
fun rememberPartLight(): PartLight {
    val indication = LocalIndication.current
    if (LocalDesk.current == null) return remember(indication) { PartLight(null, indication) }
    return remember(indication) { PartLight(MutableInteractionSource(), indication) }
}

/** Around the whole. */
fun Modifier.clickable(light: PartLight, onClick: () -> Unit): Modifier =
    if (light.source == null) clickable(interactionSource = null, indication = light.indication, onClick = onClick)
    else clickable(interactionSource = light.source, indication = null, onClick = onClick).handOverLink()

/** The part, after it was clipped. */
fun Modifier.lightsUp(light: PartLight): Modifier = if (light.source == null) this else indication(light.source, light.indication)

/** The hand a link has. */
fun Modifier.handOverLink(): Modifier = pointerHoverIcon(PointerIcon.Hand)
