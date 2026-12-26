package dev.streamdl.app.ui.desk

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * On a page or a list that scrolls up and down: on a computer it has a slim bar at its side, and Page
 * Down and its like move it. Only drawn: nothing is composed or laid out while it moves.
 */
@Composable
fun Modifier.scrolls(state: ScrollableState): Modifier = if (LocalDesk.current == null) this else this then ScrollBar(state)

private data class ScrollBar(val state: ScrollableState) : ModifierNodeElement<ScrollBarNode>() {
    override fun create() = ScrollBarNode(state)
    override fun update(node: ScrollBarNode) = node.show(state)
}

/** The part of the bar that is held: from [top], [length] long. */
internal data class Thumb(val top: Float, val length: Float)

/** For a page of [content] seen through [view], [at] from its top, on a bar [track] long. Null: all of it is in sight. */
internal fun thumbOf(content: Float, view: Float, at: Float, track: Float, least: Float): Thumb? {
    if (content <= view + 1f || track <= least) return null
    val length = (track * view / content).coerceIn(least, track)
    return Thumb((track - length) * (at / (content - view)).coerceIn(0f, 1f), length)
}

/**
 * How long a list is and how far it was scrolled, of which only the items in sight are laid out. The sizes of
 * those seen before are kept: with an average alone the bar would jump where the items differ.
 */
internal class SeenSizes {
    private val sizes = HashMap<Int, Int>()
    private var count = -1
    private var sum = 0L

    fun seen(count: Int, items: Iterable<Pair<Int, Int>>) {
        if (count != this.count) {
            this.count = count
            sizes.clear()
            sum = 0
        }
        for ((index, size) in items) sum += size - (sizes.put(index, size) ?: 0)
    }

    private val average: Float get() = if (sizes.isEmpty()) 0f else sum.toFloat() / sizes.size

    /** All of them, [spacing] apart. */
    fun length(spacing: Int): Float = sum + average * (count - sizes.size) + spacing * (count - 1).coerceAtLeast(0)

    /** Where the one at [index] starts. */
    fun start(index: Int, spacing: Int): Float {
        var at = 0f
        for (i in 0 until index) at += (sizes[i]?.toFloat() ?: average) + spacing
        return at
    }

    /** The one at [place], and how far in it that is. */
    fun find(place: Float, spacing: Int): Pair<Int, Int> {
        var rest = place.coerceAtLeast(0f)
        for (i in 0 until count) {
            val size = (sizes[i]?.toFloat() ?: average) + spacing
            if (rest < size) return i to rest.roundToInt()
            rest -= size
        }
        return (count - 1).coerceAtLeast(0) to 0
    }
}

private class ScrollBarNode(private var state: ScrollableState) : Modifier.Node(), DrawModifierNode, PointerInputModifierNode {
    private val sizes = SeenSizes()
    private var over by mutableStateOf(false)

    /** Where in the thumb the mouse holds it. */
    private var hold by mutableStateOf<Float?>(null)
    private var moving: Job? = null

    /** As drawn last, for the mouse. */
    private var content = 0f
    private var view = 0f
    private var thumb: Thumb? = null

    override fun onAttach() {
        DeskKeys.shown(state)
    }

    override fun onDetach() {
        DeskKeys.gone(state)
        over = false
        hold = null
    }

    fun show(state: ScrollableState) {
        if (isAttached) {
            DeskKeys.gone(this.state)
            DeskKeys.shown(state)
        }
        this.state = state
    }

    /** Read when it is drawn: that alone is done again when the page moves. */
    private fun measure(): Float = when (val state = state) {
        is LazyListState -> {
            val info = state.layoutInfo
            sizes.seen(info.totalItemsCount, info.visibleItemsInfo.map { it.index to it.size })
            view = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            content = sizes.length(info.mainAxisItemSpacing) + info.beforeContentPadding + info.afterContentPadding
            sizes.start(state.firstVisibleItemIndex, info.mainAxisItemSpacing) + state.firstVisibleItemScrollOffset
        }
        is LazyGridState -> {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            val rows = if (last == null) 0 else last.row + 1 + (info.totalItemsCount - 1 - last.index + info.maxSpan - 1) / info.maxSpan.coerceAtLeast(1)
            sizes.seen(rows, info.visibleItemsInfo.groupBy { it.row }.map { (row, items) -> row to items.maxOf { it.size.height } })
            view = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            content = sizes.length(info.mainAxisItemSpacing) + info.beforeContentPadding + info.afterContentPadding
            val first = info.visibleItemsInfo.firstOrNull { it.index == state.firstVisibleItemIndex }?.row ?: 0
            sizes.start(first, info.mainAxisItemSpacing) + state.firstVisibleItemScrollOffset
        }
        is ScrollState -> {
            view = state.viewportSize.toFloat()
            content = view + state.maxValue
            state.value.toFloat()
        }
        else -> 0f
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val at = measure()
        val edge = 3.dp.toPx()
        val bar = thumbOf(content, view, at, size.height - 2 * edge, 36.dp.toPx()).also { thumb = it } ?: return
        val held = hold != null
        val width = (if (over || held) 9.dp else 5.dp).toPx()
        drawRoundRect(
            Palette.TextFaint, topLeft = Offset(size.width - width - edge, edge + bar.top), size = Size(width, bar.length),
            cornerRadius = CornerRadius(width / 2), alpha = if (held) 0.9f else if (over) 0.7f else 0.38f,
        )
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        // Before what is under the bar.
        if (pass != PointerEventPass.Initial) return
        val mouse = pointerEvent.changes.firstOrNull()?.takeIf { it.type == PointerType.Mouse } ?: return
        val bar = thumb
        val edge = with(requireDensity()) { 14.dp.toPx() }
        val there = bar != null && pointerEvent.type != PointerEventType.Exit && mouse.position.x in bounds.width - edge..bounds.width.toFloat() && mouse.position.y in 0f..bounds.height.toFloat()
        if (over != there) over = there
        val held = hold
        when (pointerEvent.type) {
            PointerEventType.Press -> if (there && pointerEvent.buttons.isPrimaryPressed) {
                mouse.consume()
                val on = mouse.position.y - bar.top
                // Beside the thumb: its middle comes to the mouse.
                hold = if (on in 0f..bar.length) on else bar.length / 2
                move(mouse.position.y, bounds)
            }
            PointerEventType.Move -> if (held != null) {
                mouse.consume()
                move(mouse.position.y, bounds)
            } else if (there) mouse.consume()
            PointerEventType.Release -> if (held != null) {
                mouse.consume()
                hold = null
            }
        }
    }

    private fun move(y: Float, bounds: IntSize) {
        val bar = thumb ?: return
        val room = (bounds.height - bar.length).coerceAtLeast(1f)
        val part = ((y - (hold ?: return)) / room).coerceIn(0f, 1f)
        // Its very end is the end of the page, also where not all sizes are known yet.
        val place = if (part == 1f) content else part * (content - view)
        moving?.cancel()
        moving = coroutineScope.launch {
            when (val state = state) {
                is LazyListState -> sizes.find(place, state.layoutInfo.mainAxisItemSpacing).let { (index, into) -> state.scrollToItem(index, into) }
                is LazyGridState -> {
                    val (row, into) = sizes.find(place, state.layoutInfo.mainAxisItemSpacing)
                    val info = state.layoutInfo
                    // The rows above can hold one wide item each; those in sight tell where the count stands.
                    val near = info.visibleItemsInfo.firstOrNull()
                    val index = if (near == null) 0 else near.index - near.column + (row - near.row) * info.maxSpan
                    state.scrollToItem(index.coerceIn(0, (info.totalItemsCount - 1).coerceAtLeast(0)), into)
                }
                is ScrollState -> state.scrollTo(place.roundToInt())
            }
        }
    }

    override fun onCancelPointerInput() {
        hold = null
        over = false
    }
}
