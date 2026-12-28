package dev.streamdl.app.ui.desk

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager

/** Around the pages: from what has the focus, the arrow keys go to the next thing in their direction (a text field keeps its own). */
@Composable
internal fun Modifier.arrowKeysMoveFocus(): Modifier {
    if (LocalDesk.current == null) return this
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    return onKeyEvent { event ->
        val to = when (event.key) {
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> null
        }
        // Focus that a click left behind is not seen: the page scrolls then.
        if (to == null || event.type != KeyEventType.KeyDown || input.inputMode != InputMode.Keyboard) return@onKeyEvent false
        if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed || event.isShiftPressed) return@onKeyEvent false
        focus.moveFocus(to)
    }
}
