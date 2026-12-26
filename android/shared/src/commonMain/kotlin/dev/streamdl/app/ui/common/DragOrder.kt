package dev.streamdl.app.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Rows of a lazy list that are held and dragged to another place among each other. The rows are
 * known by their keys in the list; other rows of the list stay where they are.
 */
@Stable
class DragOrder internal constructor(private val list: LazyListState, private val scope: CoroutineScope, private val haptic: HapticFeedback) {
    /** The keys in the order to show while a row is dragged; null: as they are. */
    var order by mutableStateOf<List<String>?>(null)
        private set

    /** The row under the finger, or on its way to its place after that. */
    var held by mutableStateOf<String?>(null)
        private set

    /** Where the held row's upper edge is, in the list's own measure. */
    private var top by mutableFloatStateOf(0f)
    private var size = 0
    private var dropping: Job? = null

    /** What is shown now, and what happens with a new order: set at every composition. */
    internal var rows: List<String> = emptyList()
    internal var onOrder: (List<String>) -> Unit = {}

    private fun place(key: String?): LazyListItemInfo? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    /** Its index among all rows of the list, reckoned from another one that is in sight. */
    private fun placeInList(key: String): Int? {
        val now = order ?: return null
        val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { now.indexOf(it.key) >= 0 } ?: return null
        return seen.index + now.indexOf(key) - now.indexOf(seen.key)
    }

    internal fun shift(key: String): Float = if (key == held) place(key)?.let { top - it.offset } ?: 0f else 0f

    internal fun take(key: String) {
        // One at a time: another finger can hold another row.
        if (held != null && dropping?.isActive != true) return
        val at = place(key) ?: return
        dropping?.cancel()
        order = rows
        held = key
        top = at.offset.toFloat()
        size = at.size
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    internal fun drag(key: String, by: Float) {
        if (held != key || dropping?.isActive == true) return
        top += by
        makeRoom()
    }

    /** The held row goes past every row whose middle its edge has passed. */
    private fun makeRoom() {
        val now = order ?: return
        val from = now.indexOf(held)
        val rows = list.layoutInfo.visibleItemsInfo.mapNotNull { row -> now.indexOf(row.key).takeIf { it >= 0 }?.let { it to row.offset + row.size / 2f } }
        // Not laid out yet since the last change: the places are those from before.
        if (from < 0 || rows.zipWithNext().any { (a, b) -> a.first > b.first }) return
        val to = rows.filter { (index, middle) -> (index > from && top + size > middle) || (index < from && top < middle) }
            .maxByOrNull { (index, _) -> abs(index - from) }?.first ?: return
        // Else the list keeps its first row in sight, and scrolls along when that is the one that moves.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        order = now.toMutableList().apply { add(to, removeAt(from)) }
        haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    /** How far the held row's own place is out of sight: above (less than 0) or below. Null: all of it. */
    private fun hidden(): Float? {
        val at = place(held) ?: return null
        val info = list.layoutInfo
        val below = at.offset + at.size - (info.viewportEndOffset - info.afterContentPadding)
        return when {
            at.offset < 0 -> at.offset.toFloat()
            below > 0 -> below.toFloat()
            else -> 0f
        }
    }

    /** At the upper or lower edge the list scrolls on: while there are rows to pass, and until the place of the first or last is in sight. */
    internal suspend fun scrollAtEdges() {
        while (held != null) {
            withFrameNanos { }
            val now = order ?: continue
            if (dropping?.isActive == true) continue
            val info = list.layoutInfo
            val edge = size / 2f
            val index = now.indexOf(held)
            val over = when {
                (index > 0 || (hidden() ?: -1f) < 0) && top < info.viewportStartOffset + edge -> top - (info.viewportStartOffset + edge)
                (index < now.lastIndex || (hidden() ?: 1f) > 0) && top + size > info.viewportEndOffset - edge -> top + size - (info.viewportEndOffset - edge)
                else -> continue
            }
            list.scrollBy((over / 4).coerceIn(-edge / 2, edge / 2))
            makeRoom()
        }
    }

    internal fun drop(key: String) {
        if (held != key || dropping?.isActive == true) return
        val now = order
        if (now != null && now != rows) onOrder(now)
        dropping = scope.launch {
            // The last change may not be laid out yet: that is done after the first of these.
            repeat(2) { withFrameNanos { } }
            // Let go while the list was scrolling: it goes on until the row's place is in sight.
            val rest = hidden()
            if (rest == null) placeInList(key)?.let { list.scrollToItem(it) } else if (rest != 0f) launch { list.animateScrollBy(rest) }
            animate(shift(key), 0f) { value, _ -> place(key)?.let { top = it.offset + value } }
            held = null
            order = null
        }
    }
}

/** [keys]: the rows that can be dragged, in their order. [onOrder] gets the new one. */
@Composable
fun rememberDragOrder(list: LazyListState, keys: List<String>, onOrder: (List<String>) -> Unit): DragOrder {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val drag = remember(list) { DragOrder(list, scope, haptic) }
    drag.rows = keys
    drag.onOrder = onOrder
    LaunchedEffect(drag.held) { drag.scrollAtEdges() }
    return drag
}

/**
 * Around a row with [key]: the others make room for the one that is held. A box of its own: the
 * row itself, with the finger on it ([dragHandle]), must stay as it is when it is taken.
 */
@Composable
fun LazyItemScope.DragPlace(drag: DragOrder, key: String, content: @Composable () -> Unit) {
    val moves = if (drag.held == key) Modifier.zIndex(1f).graphicsLayer { translationY = drag.shift(key) } else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
    if (drag.held == key) {
        // The list must not throw it away while it is out of sight for a moment: the finger is on it.
        val row = LocalPinnableContainer.current
        DisposableEffect(row) {
            val pin = row?.pin()
            onDispose { pin?.release() }
        }
    }
    Box(moves.fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
}

/**
 * Held for a moment, the row can be dragged; with a mouse at once, as soon as it is moved with the
 * button down. After `clickable`: letting go is no tap then.
 */
fun Modifier.dragHandle(drag: DragOrder, key: String): Modifier = pointerInput(drag, key) {
    try {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = (if (down.type == PointerType.Mouse) awaitMouseDrag(down) else awaitLongPressOrCancellation(down.id)) ?: return@awaitEachGesture
            drag.take(key)
            val moved = drag(start.id) {
                drag.drag(key, it.positionChange().y)
                it.consume()
            }
            if (moved) currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
            drag.drop(key)
        }
    } finally {
        // The row went away under the finger.
        drag.drop(key)
    }
}

/** Until the mouse was moved up or down with its button held. Null: it was let go before. */
private suspend fun AwaitPointerEventScope.awaitMouseDrag(down: PointerInputChange): PointerInputChange? {
    if (!currentEvent.buttons.isPrimaryPressed) return null
    while (true) {
        val now = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (!now.pressed || now.isConsumed) return null
        if (abs(now.position.y - down.position.y) > MOUSE_SLOP.toPx()) return now.also { it.consume() }
    }
}

/** Less is a click with a hand that is not quite still. */
private val MOUSE_SLOP = 4.dp
