package dev.streamdl.app.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import dev.streamdl.app.desktop.mac.MacApp
import dev.streamdl.app.platform.KeyValueStore
import java.awt.Desktop
import java.awt.Dimension
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.MouseEvent
import kotlin.math.abs

/**
 * Picture in picture: the app's own window, small, without its title bar and over the other programs, for as long as a
 * film plays in it. (What the film is drawn into stays as it is, so nothing of it stops.) Window's thread only.
 */
internal class SmallWindow(private val window: ComposeWindow, private val fullScreen: FullScreen, private val settings: KeyValueStore) {
    var on by mutableStateOf(false)
        private set

    /** Makes the window again what it was. */
    private var back: (() -> Unit)? = null
    private var wasFull = false
    private var shape = 0.0

    /** Of the film, its width by its height. The next one can have another. */
    fun shapeIs(now: Double) {
        if (now == shape || now <= 0) return
        shape = now
        if (on && back != null && grip == null) place(SmallPlace.reshaped(window.bounds, now, room()))
    }

    fun toggle() = if (on) leave() else open()

    private fun open() {
        if (on || !isPossible) return
        on = true
        val home = room()
        val place = SmallPlace.read(settings)?.let { SmallPlace.fit(it, shape, rooms()) } ?: SmallPlace.first(shape, home)
        // (Windows lets a window that covers the screen become a small one at once.)
        wasFull = fullScreen.on && Os.current == Os.MAC
        if (wasFull) MacApp.leaveFullScreen { if (on && back == null) shrink(place) } else shrink(place)
    }

    private fun shrink(place: Rectangle) {
        AppWindow.isCovering = true
        val least = window.minimumSize
        val bounds = window.bounds
        window.minimumSize = Dimension(SmallPlace.MIN_WIDTH, SmallPlace.MIN_HEIGHT)
        val framed = if (Os.current == Os.MAC) MacApp.withoutFrame(window) else Windows.withoutFrame(window)
        window.isAlwaysOnTop = true
        place(place)
        back = {
            window.isAlwaysOnTop = false
            framed()
            // (On Windows that has put it back where it was, too.)
            if (Os.current == Os.MAC) window.bounds = bounds
            window.minimumSize = least
        }
    }

    /** [full]: into the full screen again, if it came from there. */
    fun leave(full: Boolean = true) {
        if (!on) return
        on = false
        grip = null
        back?.let {
            SmallPlace.save(settings, window.bounds)
            it()
        }
        back = null
        AppWindow.isCovering = Os.current == Os.WINDOWS && fullScreen.on
        // (A click on the small window has left the other program in front.)
        if (full) {
            if (Os.current == Os.MAC) Desktop.getDesktop().requestForeground(true)
            window.comeForward()
        }
        if (wasFull && full && !fullScreen.on) fullScreen.toggle()
        wasFull = false
    }

    private fun place(bounds: Rectangle) {
        window.bounds = bounds
        window.validate()
    }

    // ---- The mouse: it moves the window, or pulls at a corner -------------------------------------

    private class Grip(val at: Point, val bounds: Rectangle, val corner: SmallPlace.Corner?)

    private var grip: Grip? = null

    /** The button that is held, or was held last, moved the window: it was no click. */
    var moved = false
        private set

    fun pressed(e: MouseEvent) {
        moved = false
        if (back == null || e.button != MouseEvent.BUTTON1) return
        val bounds = window.bounds
        val at = e.locationOnScreen
        grip = Grip(at, bounds, SmallPlace.corner(Point(at.x - bounds.x, at.y - bounds.y), bounds.size))
    }

    fun dragged(e: MouseEvent) {
        val grip = grip ?: return
        val by = e.locationOnScreen.let { Point(it.x - grip.at.x, it.y - grip.at.y) }
        if (!moved && abs(by.x) + abs(by.y) < STILL) return
        moved = true
        if (grip.corner != null) return place(SmallPlace.pulled(grip.bounds, grip.corner, by, room()))
        window.setLocation(grip.bounds.x + by.x, grip.bounds.y + by.y)
    }

    fun released() {
        if (grip == null) return
        grip = null
        if (!moved) return
        val bounds = window.bounds
        val seen = SmallPlace.inside(bounds, SmallPlace.roomOf(bounds, rooms()) ?: room())
        if (seen != bounds) place(seen)
        SmallPlace.save(settings, seen)
    }

    // ---- The screens --------------------------------------------------------------------------------

    /** What the screen the window is on has beside its task bar. */
    private fun room() = room(window.graphicsConfiguration)
    private fun rooms() = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { room(it.defaultConfiguration) }

    private fun room(of: GraphicsConfiguration): Rectangle {
        val edges = Toolkit.getDefaultToolkit().getScreenInsets(of)
        return of.bounds.run { Rectangle(x + edges.left, y + edges.top, width - edges.left - edges.right, height - edges.top - edges.bottom) }
    }

    companion object {
        /** (Java keeps counting the title bar in, where a desktop of Linux has taken it away.) */
        val isPossible get() = Os.current != Os.LINUX

        /** A hand that clicks is never quite still. */
        private const val STILL = 5
    }
}
