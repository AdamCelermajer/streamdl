package dev.streamdl.app.desktop.mac

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.WindowPlace
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowEvent
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.KeyStroke
import javax.swing.UIManager

/** What an app has on macOS beside its window: a name, dark title bars, the menu bar and its keys, and the full screen. */
internal object MacApp {
    /** Before the first window. [quit]: what "Quit StreamDL" does; the app ends itself then, and the place in an open video is kept. */
    fun setUp(quit: () -> Unit = ::close) {
        System.setProperty("apple.awt.application.name", "StreamDL")
        System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
        System.setProperty("apple.laf.useScreenMenuBar", "true")
        EventQueue.invokeLater {
            // (Only this one puts a menu into the bar at the top of the screen.)
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
            val desktop = Desktop.getDesktop()
            desktop.setQuitHandler { _, _ -> quit() }
            desktop.setDefaultMenuBar(menuBar())
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(::onKey)
            Cocoa.onMain(::keepSize)
        }
    }

    // (Kept for good: the system knows only their addresses.)
    private val sizes = mutableListOf<Cocoa.Observer>()

    /** A window is as large after the full screen as it was before. (Java's come back as large as the screen.) */
    private fun keepSize() {
        var before: Cocoa.Rect.ByValue? = null
        var there = emptyList<Rectangle>()
        sizes += Cocoa.Observer(null, "NSWindowWillEnterFullScreenNotification") {
            before = Cocoa.rect(it, "frame")
            there = screens()
        }
        sizes += Cocoa.Observer(null, "NSWindowDidExitFullScreenNotification") { window ->
            val frame = before ?: return@Observer
            // The screen it was on can be gone by now.
            screens().takeIf { it != there }?.let { left -> move(frame, left) }
            Cocoa.send(window, "setFrame:display:", frame, 1)
            left?.let(EventQueue::invokeLater)
            left = null
        }
    }

    // (The main thread.)
    private var left: Runnable? = null

    /** Ends the full screen; [then] comes on the window's thread when the window has its old size again. */
    fun leaveFullScreen(then: () -> Unit) {
        Cocoa.onMain { left = Runnable(then) }
        toggleFullScreen()
    }

    /** The screens there are; the first is the one with the menu bar. (On macOS up is more, in a [Rectangle] down is: all are turned over.) */
    private fun screens(): List<Rectangle> {
        val all = Cocoa.pointer(Cocoa.type("NSScreen"), "screens") ?: return emptyList()
        return List(Cocoa.long(all, "count").toInt()) { i -> turned(Cocoa.rect(Cocoa.pointer(all, "objectAtIndex:", i.toLong())!!, "frame")) }
    }

    internal fun turned(rect: Cocoa.Rect) = Rectangle(rect.x.toInt(), -(rect.y + rect.height).toInt(), rect.width.toInt(), rect.height.toInt())

    internal fun move(frame: Cocoa.Rect, screens: List<Rectangle>) {
        val to = WindowPlace.onScreen(turned(frame), screens)
        frame.x = to.x.toDouble()
        frame.y = -(to.y + to.height).toDouble()
        frame.width = to.width.toDouble()
        frame.height = to.height.toDouble()
    }

    /** The full screen of macOS itself, in or out. */
    fun toggleFullScreen() = tell("toggleFullScreen:")

    /**
     * [window] without its title bar, on every desktop and over the full screen of other programs; returns what ends that.
     * (It stays a window of the system, with its shadow and its round corners.)
     */
    fun withoutFrame(window: ComposeWindow): () -> Unit {
        var before = 0L
        frame(window, bare = true) {
            before = Cocoa.long(it, "collectionBehavior")
            before and FULL_SCREEN.inv() or EVERYWHERE
        }
        return { frame(window, bare = false) { before } }
    }

    private fun frame(window: ComposeWindow, bare: Boolean, behavior: (Pointer) -> Long) {
        window.rootPane.putClientProperty("apple.awt.fullWindowContent", bare)
        window.rootPane.putClientProperty("apple.awt.transparentTitleBar", bare)
        window.rootPane.putClientProperty("apple.awt.windowTitleVisible", !bare)
        val kept = Cocoa.retain(Pointer(window.windowHandle))
        Cocoa.onMain {
            for (button in 0L..2L) Cocoa.pointer(kept, "standardWindowButton:", button)?.let { Cocoa.send(it, "setHidden:", if (bare) 1 else 0) }
            liesOver(kept, bare, behavior(kept))
            Cocoa.release(kept)
        }
    }

    /**
     * A click on [window] leaves the other program in front then, as with the system's own small windows. macOS lets only
     * such a window lie over the full screen of another program, and asks for it when its [behavior] is new.
     */
    fun liesOver(window: Pointer, on: Boolean, behavior: Long) {
        if (Cocoa.knows(window, "_setPreventsActivation:") && Cocoa.knows(window, "_preventsActivation") && Cocoa.flag(window, "_preventsActivation") != on) {
            if (on) Cocoa.saysTheSame(window, "_isNonactivatingPanel", "_preventsActivation")
            Cocoa.send(window, "_setPreventsActivation:", if (on) 1 else 0)
        }
        Cocoa.send(window, "setCollectionBehavior:", 0L)
        Cocoa.send(window, "setCollectionBehavior:", behavior)
    }

    /** Of the system's windows, in points. */
    val CORNER = if ((System.getProperty("os.version").substringBefore('.').toIntOrNull() ?: 0) >= 26) 16.0 else 10.0

    /** AppKit's NSWindow.CollectionBehavior: on every desktop, and beside a full screen. */
    const val EVERYWHERE = 1L or (1L shl 8)
    private const val FULL_SCREEN = 1L shl 7

    /** What the title bar's buttons do. (Java's own way to minimize never returns when the window is as large as the screen.) */
    private fun tell(what: String) {
        val window = window()?.takeIf { it.isShowing }?.windowHandle ?: return
        val kept = Cocoa.retain(Pointer(window))
        Cocoa.onMain {
            Cocoa.send(kept, what, null)
            Cocoa.release(kept)
        }
    }

    private class Entry(val name: String, val key: KeyStroke, val action: () -> Unit)

    private val entries = listOf(
        Entry("Close", KeyStroke.getKeyStroke(KeyEvent.VK_W, InputEvent.META_DOWN_MASK), ::close),
        Entry("Minimize", KeyStroke.getKeyStroke(KeyEvent.VK_M, InputEvent.META_DOWN_MASK)) { tell("performMiniaturize:") },
        Entry("Full Screen", KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.META_DOWN_MASK or InputEvent.CTRL_DOWN_MASK), ::toggleFullScreen),
    )

    private fun menuBar() = JMenuBar().apply {
        add(JMenu("Window").apply {
            for (entry in entries) add(JMenuItem(entry.name).apply { accelerator = entry.key }).addActionListener { entry.action() }
        })
    }

    /** Java leaves the keys of the menu to the window that has the focus, and that does not know this menu. */
    private fun onKey(e: KeyEvent): Boolean {
        val entry = entries.find { it.key == KeyStroke.getKeyStrokeForEvent(e) } ?: return false
        entry.action()
        e.consume()
        return true
    }

    private fun window(): ComposeWindow? = Window.getWindows().firstNotNullOfOrNull { (it as? ComposeWindow)?.takeIf(Window::isDisplayable) }

    private fun close() {
        window()?.let { it.dispatchEvent(WindowEvent(it, WindowEvent.WINDOW_CLOSING)) }
    }
}
