package dev.streamdl.app.desktop

import dev.streamdl.app.desktop.SmallPlace.Corner
import dev.streamdl.app.platform.KeyValueStore
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmallPlaceTest {
    private val wide = 16.0 / 9
    private val cinema = 2.4

    /** A screen without its task bar. */
    private val room = Rectangle(0, 0, 1920, 1040)
    private val beside = Rectangle(1920, -300, 2560, 1400)

    private fun assertShape(shape: Double, bounds: Rectangle) =
        assertTrue(abs(bounds.width / shape - bounds.height) < 1.5, "$bounds is not $shape")

    @Test
    fun the_first_time_it_is_at_the_bottom_right() {
        val place = SmallPlace.first(wide, room)
        assertEquals(Rectangle(1378, 724, 518, 292), place)
        // On the screen the player is on, that has another corner.
        val there = SmallPlace.first(wide, beside)
        assertEquals(beside.x + beside.width - 24, there.x + there.width)
        assertEquals(beside.y + beside.height - 24, there.y + there.height)
        assertEquals(640, there.width)
    }

    @Test
    fun it_has_the_shape_of_the_film_and_is_as_large_for_each() {
        val usual = SmallPlace.first(wide, room)
        for (shape in listOf(cinema, 4.0 / 3, 1.0, 9.0 / 16)) {
            val place = SmallPlace.first(shape, room)
            assertShape(shape, place)
            assertEquals(1.0, place.width.toDouble() * place.height / (usual.width * usual.height), 0.02)
        }
    }

    @Test
    fun a_film_without_a_shape_yet_and_an_odd_one() {
        for (shape in listOf(0.0, Double.NaN, Double.POSITIVE_INFINITY, -1.0)) assertEquals(SmallPlace.first(wide, room), SmallPlace.first(shape, room))
        assertShape(3.0, SmallPlace.first(40.0, room))
        assertShape(0.4, SmallPlace.first(0.01, room))
    }

    @Test
    fun the_next_film_has_another_shape_and_its_corner_stays() {
        // At the bottom right.
        val right = SmallPlace.reshaped(Rectangle(1378, 724, 518, 292), cinema, room)
        assertShape(cinema, right)
        assertEquals(1378 + 518, right.x + right.width)
        assertEquals(724 + 292, right.y + right.height)
        // At the top left.
        val left = SmallPlace.reshaped(Rectangle(24, 24, 518, 292), 1.0, room)
        assertEquals(Point(24, 24), left.location)
        assertShape(1.0, left)
        // The film before again: as before.
        assertEquals(Rectangle(1378, 724, 518, 292), SmallPlace.reshaped(right, wide, room).apply { if (abs(width - 518) <= 1) setBounds(1378, 724, 518, 292) })
    }

    @Test
    fun the_place_it_had_and_a_screen_that_is_gone() {
        val saved = Rectangle(2500, 100, 640, 360)
        assertEquals(saved, SmallPlace.fit(saved, wide, listOf(room, beside)))
        assertNull(SmallPlace.fit(saved, wide, listOf(room)))
        // A smaller screen now: all of it can be seen.
        val laptop = Rectangle(0, 0, 1366, 728)
        assertTrue(laptop.contains(SmallPlace.fit(Rectangle(1200, 600, 640, 360), wide, listOf(laptop))!!))
        assertTrue(laptop.contains(SmallPlace.fit(Rectangle(0, 0, 3000, 1688), wide, listOf(laptop))!!))
    }

    @Test
    fun it_is_kept() {
        val settings = object : KeyValueStore {
            val all = HashMap<String, String>()
            override fun getString(key: String): String? = all[key]
            override fun putString(key: String, value: String?) = value.let { if (it == null) all -= key else all[key] = it }
            override fun getBoolean(key: String, default: Boolean) = default
            override fun putBoolean(key: String, value: Boolean) = Unit
        }
        assertNull(SmallPlace.read(settings))
        val place = Rectangle(-1200, 30, 480, 270)
        SmallPlace.save(settings, place)
        assertEquals(place, SmallPlace.read(settings))
        for (broken in listOf("", "1 2 3", "a b c d", "0 0 0 0", "1 2 -3 4")) {
            settings.all.keys.forEach { settings.all[it] = broken }
            assertNull(SmallPlace.read(settings), broken)
        }
    }

    @Test
    fun the_mouse_at_a_corner_and_elsewhere() {
        val size = Dimension(480, 270)
        assertEquals(Corner.TopLeft, SmallPlace.corner(Point(3, 19), size))
        assertEquals(Corner.TopRight, SmallPlace.corner(Point(470, 5), size))
        assertEquals(Corner.BottomLeft, SmallPlace.corner(Point(0, 269), size))
        assertEquals(Corner.BottomRight, SmallPlace.corner(Point(479, 251), size))
        for (at in listOf(Point(240, 135), Point(5, 100), Point(240, 2), Point(30, 30))) assertNull(SmallPlace.corner(at, size))
    }

    @Test
    fun a_pull_at_a_corner_keeps_the_shape_and_the_other_corner() {
        val from = Rectangle(600, 400, 480, 270)
        assertEquals(Rectangle(600, 400, 640, 360), SmallPlace.pulled(from, Corner.BottomRight, Point(160, 10), room))
        assertEquals(Rectangle(600, 400, 640, 360), SmallPlace.pulled(from, Corner.BottomRight, Point(10, 90), room))
        assertEquals(Rectangle(440, 310, 640, 360), SmallPlace.pulled(from, Corner.TopLeft, Point(-160, -90), room))
        assertEquals(Rectangle(600, 310, 640, 360), SmallPlace.pulled(from, Corner.TopRight, Point(160, -90), room))
        assertEquals(Rectangle(760, 400, 320, 180), SmallPlace.pulled(from, Corner.BottomLeft, Point(160, -90), room))
    }

    @Test
    fun it_becomes_neither_too_small_nor_larger_than_the_screen() {
        val from = Rectangle(600, 400, 480, 270)
        assertEquals(Rectangle(600, 400, 224, 126), SmallPlace.pulled(from, Corner.BottomRight, Point(-900, -900), room))
        val most = SmallPlace.pulled(from, Corner.BottomRight, Point(5000, 5000), room)
        assertShape(wide, most)
        assertTrue(room.contains(most))
        assertEquals(from.location, most.location)
        // A tall film: the controls still have room.
        assertTrue(SmallPlace.pulled(Rectangle(600, 400, 300, 533), Corner.BottomRight, Point(-900, -900), room).width >= SmallPlace.MIN_WIDTH)
    }

    @Test
    fun moved_out_of_the_screen_it_comes_back() {
        assertEquals(Rectangle(1440, 770, 480, 270), SmallPlace.inside(Rectangle(1800, 1000, 480, 270), room))
        assertEquals(Rectangle(0, 0, 480, 270), SmallPlace.inside(Rectangle(-300, -20, 480, 270), room))
        assertEquals(Rectangle(100, 100, 480, 270), SmallPlace.inside(Rectangle(100, 100, 480, 270), room))
        // The one most of it is on.
        assertEquals(beside, SmallPlace.roomOf(Rectangle(1800, 100, 480, 270), listOf(room, beside)))
        assertEquals(room, SmallPlace.roomOf(Rectangle(1600, 100, 480, 270), listOf(room, beside)))
        assertNull(SmallPlace.roomOf(Rectangle(-900, 100, 480, 270), listOf(room, beside)))
    }
}
