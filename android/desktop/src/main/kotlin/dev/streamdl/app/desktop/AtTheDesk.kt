@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.streamdl.app.desktop

import androidx.compose.foundation.DarkDefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalPlatformPrefetchScheduler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.streamdl.app.ui.desk.Desk
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.PageMove
import kotlinx.coroutines.launch
import java.awt.AWTEvent
import java.awt.Component
import java.awt.KeyEventPostProcessor
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities

/** Around the app's screens: they are used with a mouse and keys here ([LocalDesk]). [window]: whose [keys] these are, unless something covers the screens. */
@Composable
internal fun AtTheDesk(window: Window?, keys: Boolean = true, fullScreen: FullScreen? = null, content: @Composable () -> Unit) {
    val desk = remember(fullScreen) { Computer(fullScreen) }
    CompositionLocalProvider(LocalDesk provides desk) { desk.Around(content) }
    val scope = rememberCoroutineScope()
    DisposableEffect(window, keys) {
        if (window == null || !keys) return@DisposableEffect onDispose { }
        val listener = WindowKeys(window, desk::toggleFullScreen) { move -> scope.launch { DeskKeys.scroll(move) } }
        listener.listen()
        onDispose { listener.stop() }
    }
}

private class Computer(private val fullScreen: FullScreen?) : Desk {
    @Composable
    override fun Around(content: @Composable () -> Unit) {
        val prefetch = remember { IdlePrefetch() }
        CompositionLocalProvider(
            LocalPlatformPrefetchScheduler provides prefetch,
            LocalDensity provides PageSize.density(),
            // The menu of a text field: light by default.
            LocalContextMenuRepresentation provides TextMenu,
            content = content,
        )
    }

    @Composable
    override fun OnBack(onBack: () -> Unit) = NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = onBack)

    override val isFullScreen: Boolean get() = fullScreen?.on == true
    override fun toggleFullScreen() {
        fullScreen?.toggle()
    }
}

// (On most keyboards + is on the key of =.)
private val LARGER = setOf(KeyEvent.VK_PLUS, KeyEvent.VK_EQUALS, KeyEvent.VK_ADD)
private val SMALLER = setOf(KeyEvent.VK_MINUS, KeyEvent.VK_SUBTRACT)

private val TextMenu = DarkDefaultContextMenuRepresentation

/**
 * The keys of the whole window that nothing on the page has taken, and the mouse's button that goes
 * back. Going back is always done as Escape: menus and sheets, which know that key, are closed first.
 */
private class WindowKeys(private val window: Window, private val fullScreen: () -> Unit, private val scroll: (PageMove) -> Unit) : KeyEventPostProcessor, AWTEventListener {
    fun listen() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventPostProcessor(this)
        Toolkit.getDefaultToolkit().addAWTEventListener(this, AWTEvent.MOUSE_EVENT_MASK)
    }

    fun stop() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventPostProcessor(this)
        Toolkit.getDefaultToolkit().removeAWTEventListener(this)
    }

    private fun isOurs(component: Component?) = component != null && (component === window || SwingUtilities.getWindowAncestor(component) === window)

    override fun postProcessKeyEvent(e: KeyEvent): Boolean {
        if (e.isConsumed || !isOurs(e.component)) return false
        val taken = when (e.id) {
            KeyEvent.KEY_PRESSED -> pressed(e)
            // (A text field takes what is typed in it.)
            KeyEvent.KEY_TYPED -> e.keyChar == '/' && DeskKeys.askSearch()
            else -> false
        }
        if (taken) e.consume()
        return taken
    }

    private fun pressed(e: KeyEvent): Boolean {
        val command = e.modifiersEx and Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx != 0
        val mac = Os.current == Os.MAC
        when {
            // A Mac has these keys for the full screen, and shows its desktop with F11.
            mac && command && e.isControlDown && e.keyCode == KeyEvent.VK_F -> fullScreen()
            command && (e.keyCode == KeyEvent.VK_K || e.keyCode == KeyEvent.VK_F) -> DeskKeys.askSearch()
            command && e.keyCode in KeyEvent.VK_1..KeyEvent.VK_9 -> DeskKeys.askPlace(e.keyCode - KeyEvent.VK_1)
            command && e.keyCode in LARGER -> PageSize.larger()
            command && e.keyCode in SMALLER -> PageSize.smaller()
            command && (e.keyCode == KeyEvent.VK_0 || e.keyCode == KeyEvent.VK_NUMPAD0) -> PageSize.usual()
            mac && command && (e.keyCode == KeyEvent.VK_OPEN_BRACKET || e.keyCode == KeyEvent.VK_LEFT) -> back(e.component)
            e.keyCode == KeyEvent.VK_F5 || (command && e.keyCode == KeyEvent.VK_R) -> DeskKeys.askRefresh()
            !mac && e.keyCode == KeyEvent.VK_F11 -> fullScreen()
            e.isAltDown && e.keyCode == KeyEvent.VK_LEFT -> back(e.component)
            e.modifiersEx and (InputEvent.ALT_DOWN_MASK or InputEvent.CTRL_DOWN_MASK or InputEvent.META_DOWN_MASK) != 0 -> return false
            else -> scroll(moveOf(e) ?: return false)
        }
        return true
    }

    private fun moveOf(e: KeyEvent): PageMove? = when (e.keyCode) {
        KeyEvent.VK_UP -> PageMove.LineUp
        KeyEvent.VK_DOWN -> PageMove.LineDown
        KeyEvent.VK_PAGE_UP -> PageMove.PageUp
        KeyEvent.VK_PAGE_DOWN -> PageMove.PageDown
        KeyEvent.VK_SPACE -> if (e.isShiftDown) PageMove.PageUp else PageMove.PageDown
        KeyEvent.VK_HOME -> PageMove.Start
        KeyEvent.VK_END -> PageMove.End
        else -> null
    }

    override fun eventDispatched(event: AWTEvent) {
        val mouse = event as? MouseEvent ?: return
        // 4 is "back" on every system; 5 would be "forward".
        if (mouse.id == MouseEvent.MOUSE_PRESSED && mouse.button == 4 && isOurs(mouse.component)) back(window.focusOwner ?: mouse.component)
    }

    private fun back(to: Component) {
        for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
            to.dispatchEvent(KeyEvent(to, id, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED))
        }
    }
}
