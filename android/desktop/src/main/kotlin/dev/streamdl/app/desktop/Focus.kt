package dev.streamdl.app.desktop

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Component
import java.awt.Container
import java.awt.Window

/** What in here takes the keys for Compose. Null: there is nothing of it. */
internal fun Component.takesKeys(): Component? = takeIf { it.keyListeners.isNotEmpty() } ?: (this as? Container)?.components?.firstNotNullOfOrNull(Component::takesKeys)

/** The keys go to the app's screens. (The window itself has no use for them: with the focus there, even Escape does nothing.) */
internal fun ComposeWindow.focusScreens() {
    (contentPane.takesKeys()?.takeIf { it.isShowing } ?: this).requestFocus()
}

/** The window comes to the front if another program is there, and has the keys. */
internal fun Window.comeForward() {
    if (isActive) return
    if (Os.current == Os.WINDOWS) Windows.comeForward(this) else toFront()
    requestFocus()
}
