package dev.streamdl.app.desktop.mac

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.WindowEvent
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.KeyStroke
import javax.swing.UIManager

/** What an app has on macOS beside its window: a name, dark title bars, and the menu bar with its keys. */
internal object MacApp {
    /** Before the first window. */
    fun setUp() {
        System.setProperty("apple.awt.application.name", "StreamDL")
        System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
        System.setProperty("apple.laf.useScreenMenuBar", "true")
        EventQueue.invokeLater {
            // (Only this one puts a menu into the bar at the top of the screen.)
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
            val desktop = Desktop.getDesktop()
            // Quit is what closing the window is: the place in an open video is kept. (The process ends by itself then.)
            desktop.setQuitHandler { _, _ -> close() }
            desktop.setDefaultMenuBar(menuBar())
        }
    }

    private fun menuBar() = JMenuBar().apply {
        val command = InputEvent.META_DOWN_MASK
        add(JMenu("Window").apply {
            add(item("Close", KeyEvent.VK_W, command) { close() })
            add(item("Minimize", KeyEvent.VK_M, command) { window()?.let { it.extendedState = it.extendedState or Frame.ICONIFIED } })
            add(item("Full Screen", KeyEvent.VK_F, command or InputEvent.CTRL_DOWN_MASK) {
                window()?.let { it.placement = if (it.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen }
            })
        })
    }

    private fun item(name: String, key: Int, modifiers: Int, action: () -> Unit) = JMenuItem(name).apply {
        accelerator = KeyStroke.getKeyStroke(key, modifiers)
        addActionListener { action() }
    }

    private fun window(): ComposeWindow? = Window.getWindows().firstNotNullOfOrNull { (it as? ComposeWindow)?.takeIf(Window::isDisplayable) }

    private fun close() {
        window()?.let { it.dispatchEvent(WindowEvent(it, WindowEvent.WINDOW_CLOSING)) }
    }
}
