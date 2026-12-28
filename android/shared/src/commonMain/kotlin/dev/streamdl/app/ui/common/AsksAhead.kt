package dev.streamdl.app.ui.common

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.IntSize
import dev.streamdl.app.ui.detail.TitleCache
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** So long a finger is on a poster, or the mouse over it, before its title is asked for: not when one only scrolls or passes. */
private const val PRESS_MS = 50L
private const val HOVER_MS = 100L

/** A title's poster: its details are on their way before the click is over. */
fun Modifier.asksAhead(kind: String, id: String): Modifier = this then AsksAhead(kind, id)

private data class AsksAhead(val kind: String, val id: String) : ModifierNodeElement<AsksAheadNode>() {
    override fun create() = AsksAheadNode(kind, id)
    override fun update(node: AsksAheadNode) {
        node.onCancelPointerInput()
        node.kind = kind
        node.id = id
    }
}

private class AsksAheadNode(var kind: String, var id: String) : Modifier.Node(), PointerInputModifierNode {
    private var job: Job? = null

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        // (Last: whether the page has taken the finger for scrolling is known then.)
        if (pass != PointerEventPass.Final) return
        when (pointerEvent.type) {
            PointerEventType.Press -> ask(PRESS_MS)
            PointerEventType.Enter -> if (pointerEvent.changes.any { it.type == PointerType.Mouse }) ask(HOVER_MS)
            PointerEventType.Move -> if (pointerEvent.changes.any { it.isConsumed }) onCancelPointerInput()
            PointerEventType.Exit -> onCancelPointerInput()
        }
    }

    private fun ask(after: Long) {
        job?.cancel()
        job = coroutineScope.launch {
            delay(after)
            TitleCache.expect(kind, id)
        }
    }

    override fun onCancelPointerInput() {
        job?.cancel()
    }
}
