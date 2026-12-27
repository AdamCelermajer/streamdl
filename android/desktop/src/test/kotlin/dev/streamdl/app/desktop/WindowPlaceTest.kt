package dev.streamdl.app.desktop

import dev.streamdl.app.desktop.mac.Cocoa
import dev.streamdl.app.desktop.mac.MacApp
import java.awt.Dimension
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindowPlaceTest {
    private val laptop = Rectangle(0, 0, 1366, 768)
    private val beside = Rectangle(1366, -200, 2560, 1440)
    private val place = Rectangle(1500, 100, 1600, 900)

    @Test
    fun a_place_that_can_be_seen_stays() {
        assertEquals(place, WindowPlace.fit(place, listOf(laptop, beside)))
        // A window's edges may be a little outside: Windows does that itself.
        assertEquals(Rectangle(-8, 0, 900, 700), WindowPlace.fit(Rectangle(-8, 0, 900, 700), listOf(laptop)))
    }

    @Test
    fun a_screen_that_is_gone() {
        assertNull(WindowPlace.fit(place, listOf(laptop)))
        // Its title bar is above the screen, or only a corner of it is left.
        assertNull(WindowPlace.fit(Rectangle(100, -400, 900, 700), listOf(laptop)))
        assertNull(WindowPlace.fit(Rectangle(1300, 100, 900, 700), listOf(laptop)))
        assertNull(WindowPlace.fit(place, emptyList()))
    }

    @Test
    fun a_window_that_was_partly_on_it() {
        val alone = listOf(laptop)
        assertEquals(laptop, WindowPlace.fit(Rectangle(-1600, 0, 2400, 800), alone))
        assertEquals(Rectangle(0, 50, 900, 700), WindowPlace.fit(Rectangle(-500, 50, 900, 700), alone))
        assertEquals(Rectangle(466, 68, 900, 700), WindowPlace.fit(Rectangle(800, 300, 900, 700), alone))
        // With both screens there it stays on both.
        val left = Rectangle(-1920, 0, 1920, 1080)
        assertEquals(Rectangle(-1600, 0, 2400, 700), WindowPlace.fit(Rectangle(-1600, 0, 2400, 700), listOf(laptop, left)))
        assertEquals(Rectangle(-1900, 10, 900, 700), WindowPlace.fit(Rectangle(-1900, 10, 900, 700), listOf(laptop, left)))
    }

    @Test
    fun the_full_screen_ends_and_its_screen_is_gone() {
        assertEquals(Rectangle(233, 34, 900, 700), WindowPlace.onScreen(Rectangle(-1500, 100, 900, 700), listOf(laptop)))
        assertEquals(laptop, WindowPlace.onScreen(place, listOf(laptop)))
        assertEquals(place, WindowPlace.onScreen(place, listOf(laptop, beside)))
        assertEquals(place, WindowPlace.onScreen(place, emptyList()))
    }

    @Test
    fun it_is_never_bigger_than_the_screen_or_too_small() {
        assertEquals(Rectangle(0, 0, 1366, 768), WindowPlace.fit(Rectangle(0, 0, 2500, 1400), listOf(laptop)))
        assertNull(WindowPlace.fit(Rectangle(10, 10, 160, 28), listOf(laptop)))
        assertEquals(Dimension(1280, 720), WindowPlace.usualSize(Rectangle(0, 0, 1366, 720)))
        assertEquals(Dimension(1280, 800), WindowPlace.usualSize(Rectangle(0, 0, 2560, 1400)))
    }

    @Test
    fun the_same_where_up_is_more() {
        val frame = Cocoa.Rect.ByValue().apply { x = 1500.0; y = 1000.0; width = 900.0; height = 700.0 }
        // (The top edge of a window on the first screen of a Mac is at its height.)
        val screen = MacApp.turned(Cocoa.Rect.ByValue().apply { width = 1440.0; height = 900.0 })
        MacApp.move(frame, listOf(screen))
        assertEquals(listOf(270.0, 100.0, 900.0, 700.0), listOf(frame.x, frame.y, frame.width, frame.height))
        MacApp.move(frame, listOf(screen))
        assertEquals(listOf(270.0, 100.0), listOf(frame.x, frame.y))
    }
}
