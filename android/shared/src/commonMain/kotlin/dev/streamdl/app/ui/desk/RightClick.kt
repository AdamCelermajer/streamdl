package dev.streamdl.app.ui.desk

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** A click with the mouse's right button; [onClick] gets where, in the window. Fingers have none. */
fun Modifier.rightClick(onClick: (Offset) -> Unit): Modifier = this then RightClick(onClick)

private data class RightClick(val onClick: (Offset) -> Unit) : ModifierNodeElement<RightClickNode>() {
    override fun create() = RightClickNode(onClick)
    override fun update(node: RightClickNode) {
        node.onClick = onClick
    }
}

private class RightClickNode(var onClick: (Offset) -> Unit) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main || pointerEvent.type != PointerEventType.Press || !pointerEvent.buttons.isSecondaryPressed) return
        val at = pointerEvent.changes.firstOrNull()?.takeIf { it.type == PointerType.Mouse && !it.isConsumed } ?: return
        at.consume()
        onClick(requireLayoutCoordinates().positionInWindow() + at.position)
    }

    override fun onCancelPointerInput() = Unit
}

/** The keys that open a menu, on what has the focus in this; [onKey] gets a place on it, in the window. */
internal fun Modifier.menuKey(onKey: (Offset) -> Unit): Modifier = this then MenuKey(onKey)

private data class MenuKey(val onKey: (Offset) -> Unit) : ModifierNodeElement<MenuKeyNode>() {
    override fun create() = MenuKeyNode(onKey)
    override fun update(node: MenuKeyNode) {
        node.onKey = onKey
    }
}

private class MenuKeyNode(var onKey: (Offset) -> Unit) : Modifier.Node(), KeyInputModifierNode {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || (event.key != Key.Menu && !(event.key == Key.F10 && event.isShiftPressed))) return false
        val here = requireLayoutCoordinates()
        onKey(here.positionInWindow() + Offset(here.size.width * 0.2f, here.size.height * 0.6f))
        return true
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false
}

/** Around a menu: it opens at [mouse] (a place in the window) and not at what it belongs to. Null: it stays there. */
fun Modifier.atMouse(mouse: Offset?): Modifier = if (mouse == null) this else layout { measurable, _ ->
    val menu = measurable.measure(Constraints())
    layout(0, 0) {
        val here = coordinates?.positionInWindow() ?: Offset.Zero
        menu.place((mouse.x - here.x).roundToInt(), (mouse.y - here.y).roundToInt())
    }
}
