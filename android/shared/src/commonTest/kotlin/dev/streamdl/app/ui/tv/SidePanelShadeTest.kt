package dev.streamdl.app.ui.tv

import androidx.compose.ui.graphics.Color
import dev.streamdl.app.ui.theme.Stage
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SidePanelShadeTest {
    /** As thick as a gradient between [stops] is at [x]. */
    private fun thickness(stops: List<Pair<Float, Color>>, x: Float): Float {
        val to = stops.indexOfFirst { it.first >= x }.coerceAtLeast(1)
        val (from, a) = stops[to - 1]
        val (until, b) = stops[to]
        return a.alpha + (b.alpha - a.alpha) * ((x - from) / (until - from))
    }

    /** One channel of the room laid over [under], in the whole steps a screen has. */
    private fun over(under: Int, room: Float, alpha: Float): Int = (under * (1 - alpha) + room * 255 * alpha).roundToInt()

    @Test
    fun one_shade_is_what_two_were() {
        val dim = Stage.Room.copy(alpha = DIMMED).alpha
        val beside = BesideStops.map { (at, room) -> at to Stage.Room.copy(alpha = room) }
        val both = besideAndDimmed()
        for (pixel in 0 until 1920) {
            val x = (pixel + 0.5f) / 1920
            for (room in listOf(Stage.Room.red, Stage.Room.green, Stage.Room.blue)) for (under in 0..255) {
                val before = over(over(under, room, dim), room, thickness(beside, x))
                val now = over(under, room, thickness(both, x))
                assertTrue(abs(before - now) <= 1, "$under at $pixel: $before, now $now")
            }
        }
    }

    @Test
    fun the_list_stands_on_the_room_itself() {
        assertEquals(Stage.Room, besideAndDimmed().last().second)
    }
}
