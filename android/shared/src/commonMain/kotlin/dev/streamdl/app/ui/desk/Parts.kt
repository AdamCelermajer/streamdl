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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay

// The small parts the computer's pages are made of.

/** Between plain and bold: names, and what can be clicked. */
private val Half = FontWeight(550)

/** The sizes of the text. */
internal object DeskText {
    val Body = TextStyle(fontFamily = DeskFonts.text, fontSize = 17.sp, lineHeight = 24.sp)
    val Strong = Body.copy(fontWeight = Half)
    val Under = Body.copy(fontSize = 16.sp, lineHeight = 22.sp)
    val Small = Body.copy(fontSize = 15.sp, lineHeight = 20.sp)

    /** What a film is about. */
    val Prose = Body.copy(fontSize = 18.sp, lineHeight = 27.sp)

    /** Figures of one width: they stand below each other, or count. */
    val Figures = Body.copy(fontFeatureSettings = "tnum")
    val Page = TextStyle(fontFamily = DeskFonts.poster, fontSize = 44.sp, lineHeight = 46.sp, fontWeight = FontWeight.Bold)
    val Head = Body.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight(650))

    /** The name of a film that brings no lettering of its own. */
    val Name = TextStyle(fontFamily = DeskFonts.poster, fontSize = 104.sp, lineHeight = 92.sp, fontWeight = FontWeight(750), letterSpacing = (-0.012).em)

    /** 4K, 1080p. */
    val Quality = TextStyle(fontFamily = DeskFonts.poster, fontSize = 34.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
}

/** Longer text on a picture. */
internal val Prose = Color(0xD9F3F2EF)

/** Behind a button, a little lighter than what is under it. */
internal val Raised = Color(0x1CF3F2EF)

/** At the sides of a page. */
internal val PageSide = 40.dp

/** Something to click with corners [round]: it lights up under the mouse and has a ring when the keys are on it. */
@Composable
internal fun Modifier.press(
    round: Dp = 7.dp, enabled: Boolean = true, label: String? = null, role: Role? = Role.Button, source: MutableInteractionSource? = null, onClick: () -> Unit,
): Modifier = clip(RoundedCornerShape(round)).clickable(source, DeskLight(round), enabled, label, role, onClick)

/** The name of what is under the mouse, or of what the keys are on. [right]: beside it, at once; else below it (or as low as there is room), after a moment. [whileOver]: is there as long as the mouse. */
@Composable
internal fun Hint(text: String, source: InteractionSource, right: Boolean = false, whileOver: @Composable () -> Unit = {}) {
    val over by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    Hint(text, over || (focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard), right)
    if (over) whileOver()
}

/** As above, where it is known if it is [wanted]. [lines]: as many as it may have. */
@Composable
internal fun Hint(text: String, wanted: Boolean, right: Boolean = false, lines: Int = 1) {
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
                return IntOffset(x.coerceIn(gap, maxOf(gap, windowSize.width - popupContentSize.width - gap)), minOf(anchorBounds.bottom, windowSize.height - popupContentSize.height - gap * 2) + gap)
            }
        }
    }
    Popup(place) {
        Text(
            text, style = DeskText.Body, color = Palette.Text, maxLines = lines, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 640.dp).shadow(6.dp, RoundedCornerShape(6.dp)).background(Palette.SlateHigh).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** A button that is only a picture. [name]: said by a screen reader, and under the mouse. */
@Composable
internal fun SquareButton(
    icon: ImageVector, name: String, modifier: Modifier = Modifier, size: Dp = 42.dp, iconSize: Dp = 24.dp, tint: Color = Palette.Text,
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
        // (Always an alpha: when it came and went with [enabled], the ground was not drawn again.)
        modifier.height(if (main) 54.dp else 42.dp).alpha(if (enabled) 1f else 0.5f).press(8.dp, enabled = enabled && !busy, onClick = onClick).background(if (main) Palette.Amber else Raised)
            .padding(start = if (icon == null && !busy) (if (main) 26.dp else 18.dp) else if (main) 22.dp else 14.dp, end = if (main) 26.dp else 18.dp),
        horizontalArrangement = Arrangement.spacedBy(if (main) 12.dp else 9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = ink, strokeWidth = 2.dp)
        else if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Text(text, style = if (main) DeskText.Strong.copy(fontSize = 18.sp, fontWeight = FontWeight(650)) else DeskText.Strong, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** As much wider at both sides than the place it takes. */
internal fun Modifier.reaches(over: Dp): Modifier = layout { measurable, constraints ->
    val more = over.roundToPx()
    val placed = measurable.measure(constraints.offset(horizontal = 2 * more))
    layout((placed.width - 2 * more).coerceAtLeast(0), placed.height) { placed.place(-more, 0) }
}

/** Between two [WordButton]s, or one and what is beside it. */
internal val WordGap = 34.dp

/**
 * Something else that can be done, beside the [DeskButton] that matters: a picture and a word. Its ground, seen
 * under the mouse, is around the place it takes. [menu]: for the mouse's right button. [said]: what a click does, for a screen reader.
 */
@Composable
internal fun WordButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, high: Dp = 54.dp, menu: (() -> List<MenuLine>)? = null, said: String? = null, onClick: () -> Unit) {
    Row(
        modifier.reaches(14.dp).height(high).then(if (menu == null) Modifier.press(8.dp, enabled = enabled && !busy, label = said, onClick = onClick) else Modifier.pressWithMenu(menu, 8.dp, enabled = enabled && !busy, label = said, onClick = onClick)).then(if (enabled) Modifier else Modifier.alpha(0.5f)).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Palette.Text, strokeWidth = 2.dp) else Icon(icon, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(24.dp))
        Text(text, style = DeskText.Body.copy(fontWeight = FontWeight.Medium), color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A round thing that turns while something is awaited, in a line of text. */
@Composable
internal fun SmallWait(modifier: Modifier = Modifier) = CircularProgressIndicator(modifier.size(18.dp), color = Palette.TextDim, strokeWidth = 2.dp)
