package dev.streamdl.app.ui.desk

import dev.streamdl.app.ui.common.PageSide
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.picturesAhead
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.KeyboardArrowRight
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * A row that goes sideways ([LazyRow]). A mouse has no finger to push it: while it is over the row,
 * there is an arrow at each end where there is more. [pictures]: how high the pictures at the top of
 * the row's items are, the arrows are in the middle of them; null: in the middle of the row.
 */
@Composable
fun SideRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(horizontal = PageSide),
    spacing: Dp = 10.dp,
    pictures: Dp? = null,
    content: LazyListScope.() -> Unit,
) = SideArrows(state, pictures, modifier) { inner ->
    LazyRow(inner, state = state, contentPadding = contentPadding, horizontalArrangement = Arrangement.spacedBy(spacing), content = content, cacheWindow = picturesAhead(state))
}

/** The arrows of a [SideRow] for any row that goes sideways. */
@Composable
fun SideArrows(state: ScrollableState, pictures: Dp?, modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    if (LocalDesk.current == null) {
        content(modifier)
        return
    }
    val mouse = remember { MutableInteractionSource() }
    val over by mouse.collectIsHoveredAsState()
    Box(modifier.hoverable(mouse)) {
        content(Modifier)
        SideArrow(state, forward = false, shown = over && state.canScrollBackward, pictures)
        SideArrow(state, forward = true, shown = over && state.canScrollForward, pictures)
    }
}

@Composable
private fun BoxScope.SideArrow(state: ScrollableState, forward: Boolean, shown: Boolean, pictures: Dp?) {
    val scope = rememberCoroutineScope()
    val size = if (pictures != null) 44.dp else 30.dp
    val end = if (forward) Alignment.CenterEnd else Alignment.CenterStart
    AnimatedVisibility(
        shown, enter = fadeIn(tween(100)), exit = fadeOut(tween(100)),
        modifier = if (pictures == null) Modifier.align(end).padding(horizontal = 4.dp)
        else Modifier.align(if (forward) Alignment.TopEnd else Alignment.TopStart).padding(horizontal = 8.dp).padding(top = (pictures - size) / 2),
    ) {
        Box(
            // Not for the keys, nor for a screen reader: they go from one item to the next.
            Modifier.focusProperties { canFocus = false }.clearAndSetSemantics { }
                .size(size).clip(CircleShape).background(Palette.SlateHigh.copy(alpha = 0.94f)).border(1.dp, Palette.Outline, CircleShape)
                .clickable(role = Role.Button) { scope.launch { state.animateScrollBy(state.sidePage(forward), tween(320, easing = FastOutSlowInEasing)) } },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = Palette.Text, modifier = if (forward) Modifier else Modifier.rotate(180f))
        }
    }
}

private fun ScrollableState.sidePage(forward: Boolean): Float = when (this) {
    is LazyListState -> layoutInfo.sidePage(forward)
    is ScrollState -> viewportSize * 0.8f * if (forward) 1 else -1
    else -> 0f
}

private fun LazyListLayoutInfo.sidePage(forward: Boolean): Float =
    sidePage(visibleItemsInfo.map { it.offset to it.size }, room = viewportEndOffset - afterContentPadding, spacing = mainAxisItemSpacing, forward = forward).toFloat()

/**
 * How far one click on an arrow moves a row, so that it starts or ends with a whole item. [items]:
 * where those in sight start and how long they are; the first whole one starts at 0 and the last
 * ends at [room] when the row stands at an end.
 */
internal fun sidePage(items: List<Pair<Int, Int>>, room: Int, spacing: Int, forward: Boolean): Int {
    if (items.isEmpty()) return 0
    if (forward) {
        // The first one that is not whole becomes the first of all; an item longer than the row is passed in pieces.
        val next = items.firstOrNull { (at, size) -> at > 0 && at + size > room } ?: return room
        return next.first
    }
    // The last one that is not whole at the start, or the one before the first, becomes the last of all.
    val before = items.lastOrNull { (at, _) -> at < 0 }?.takeIf { (at, size) -> at + size < room }
    val end = before?.let { (at, size) -> at + size } ?: (items.first().first - spacing)
    return (end - room).coerceAtMost(-1)
}
