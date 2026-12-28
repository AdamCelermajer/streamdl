package dev.streamdl.app.ui.desk

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key

// `Key.Menu` is no key of a computer's keyboard: this is AWT's VK_CONTEXT_MENU, at its usual place.
private val ContextMenu = Key((1L shl 32) or 525L)

/** The key with the menu on it, or Shift+F10: what a right click does, by keyboard. */
internal val KeyEvent.opensMenu: Boolean get() = key == ContextMenu || (key == Key.F10 && isShiftPressed)
