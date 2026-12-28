package dev.streamdl.app.ui.discover

import androidx.compose.ui.focus.FocusDirection
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideWidth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeskGridTest {
    /** Four in a row: 0 to 3, 4 to 7, 8 and 9. */
    private fun from(at: Int, to: FocusDirection) = step(at, count = 10, columns = 4, to)

    @Test
    fun arrowKeysGoFromPosterToPoster() {
        assertEquals(2, from(1, FocusDirection.Right))
        assertEquals(0, from(1, FocusDirection.Left))
        assertEquals(5, from(1, FocusDirection.Down))
        assertEquals(1, from(5, FocusDirection.Up))
    }

    @Test
    fun atTheEdgeTheKeyGoesOnToWhatIsBeside() {
        assertNull(from(3, FocusDirection.Right))
        assertNull(from(9, FocusDirection.Right))
        assertNull(from(4, FocusDirection.Left))
        assertNull(from(2, FocusDirection.Up))
        assertNull(step(0, count = 0, columns = 4, FocusDirection.Down))
    }

    @Test
    fun aShortLastRowIsReachedAndNotLeft() {
        assertEquals(9, from(7, FocusDirection.Down))
        assertEquals(9, from(9, FocusDirection.Down))
        assertEquals(8, from(8, FocusDirection.Down))
    }

    @Test
    fun aGridHasThePostersThatWereDrawn() {
        fun library(window: Int) = postersIn(window - SideWidth.value - 2 * PageSide.value, usual = 190f, few = 1)
        assertEquals(listOf(8, 6, 4), listOf(1920, 1488, 1046).map(::library))
        // Beside the details of the chosen title.
        fun discover(window: Int) = postersIn(window - SideWidth.value - PageSide.value - 560, usual = 230f, few = 5)
        assertEquals(listOf(5, 5, 7), listOf(1920, 1488, 2460).map(::discover))
        assertEquals(1, postersIn(100f, usual = 190f, few = 5))
    }

    @Test
    fun howLongAFilmIsIsSaidInHours() {
        assertEquals(listOf("12\u00A0min", "1\u00A0h", "1\u00A0h 53\u00A0min", "2h 3min", null), listOf("12 min", "60min", "113 min", "2h 3min", null).map(::runtimeText))
    }
}
