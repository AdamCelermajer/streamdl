package dev.streamdl.app.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay



// The small parts the computer's pages are made of.

/** The sizes of the text. */
internal object DeskText {
    val Body = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    val Strong = Body.copy(fontWeight = FontWeight.SemiBold)
    val Under = TextStyle(fontSize = 13.sp, lineHeight = 17.sp)
    val Small = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)

    /** Figures of one width: they stand below each other, or count. */
    val Figures = Body.copy(fontFeatureSettings = "tnum")
    val Page = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    val Head = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
}

/** Longer text on a picture. */
internal val Prose = Color(0xFFDCD5CB)

/** Behind a button, a little lighter than what is under it. */
internal val Raised = Color(0x1CF5F1EB)

/** At the sides of a page. */
internal val PageSide = 24.dp

/** Something to click with corners [round]: it lights up under the mouse and has a ring when the keys are on it. */
@Composable
internal fun Modifier.press(
    round: Dp = 7.dp, enabled: Boolean = true, label: String? = null, role: Role? = Role.Button, source: MutableInteractionSource? = null, onClick: () -> Unit,
): Modifier = clip(RoundedCornerShape(round)).clickable(source, DeskLight(round), enabled, label, role, onClick)

/** The name of what is under the mouse, or of what the keys are on. [right]: beside it, at once; else below it, after a moment. */
@Composable
internal fun Hint(text: String, source: InteractionSource, right: Boolean = false) {
    val over by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val wanted = over || (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard)
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(wanted) {
        if (wanted && !right) delay(500)
        shown = wanted
    }
    if (!shown) return
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val place = remember(right, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                if (right) return IntOffset(anchorBounds.right + gap, anchorBounds.center.y - popupContentSize.height / 2)
                val x = anchorBounds.center.x - popupContentSize.width / 2
                return IntOffset(x.coerceIn(gap, maxOf(gap, windowSize.width - popupContentSize.width - gap)), anchorBounds.bottom + gap)
            }
        }
    }
    Popup(place) {
        Text(
            text, style = DeskText.Body, color = Palette.Text, maxLines = 1,
            modifier = Modifier.shadow(6.dp, RoundedCornerShape(6.dp)).background(Palette.SlateHigh).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** A button that is only a picture. [name]: said by a screen reader, and under the mouse. */
@Composable
internal fun SquareButton(
    icon: ImageVector, name: String, modifier: Modifier = Modifier, size: Dp = 32.dp, iconSize: Dp = 18.dp, tint: Color = Palette.Text,
    enabled: Boolean = true, back: Color = Color.Transparent, onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.size(size).press(enabled = enabled, source = source, onClick = onClick).background(back), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = name, tint = if (enabled) tint else tint.copy(alpha = 0.33f), modifier = Modifier.size(iconSize))
        Hint(name, source)
    }
}

/** [main]: the one thing to do here. */
@Composable
internal fun DeskButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = false, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    val ink = if (main) MaterialTheme.colorScheme.onPrimary else Palette.Text
    Row(
        modifier.height(36.dp).press(enabled = enabled && !busy, onClick = onClick).background(if (main) Palette.Amber else Raised)
            .then(if (enabled) Modifier else Modifier.alpha(0.5f)).padding(start = if (icon != null || busy) 12.dp else 16.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = ink, strokeWidth = 2.dp)
        else if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Text(text, style = DeskText.Strong, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A round thing that turns while something is awaited, in a line of text. */
@Composable
internal fun SmallWait(modifier: Modifier = Modifier) = CircularProgressIndicator(modifier.size(16.dp), color = Palette.TextDim, strokeWidth = 2.dp)
