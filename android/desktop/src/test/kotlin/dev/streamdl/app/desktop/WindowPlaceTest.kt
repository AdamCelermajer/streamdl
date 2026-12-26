package dev.streamdl.app.desktop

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
    fun it_is_never_bigger_than_the_screen_or_too_small() {
        assertEquals(Rectangle(0, 0, 1366, 768), WindowPlace.fit(Rectangle(0, 0, 2500, 1400), listOf(laptop)))
        assertNull(WindowPlace.fit(Rectangle(10, 10, 160, 28), listOf(laptop)))
        assertEquals(Dimension(1280, 720), WindowPlace.usualSize(Rectangle(0, 0, 1366, 720)))
        assertEquals(Dimension(1280, 800), WindowPlace.usualSize(Rectangle(0, 0, 2560, 1400)))
    }
}
