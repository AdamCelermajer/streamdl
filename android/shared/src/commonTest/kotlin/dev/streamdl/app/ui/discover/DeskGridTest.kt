package dev.streamdl.app.ui.discover

import androidx.compose.ui.focus.FocusDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun aRowOfPostersFillsTheWindow() {
        for (window in listOf(420, 900, 1280, 1920, 3840)) {
            val width = rowPoster(window)
            assertTrue(width >= posterLeast(window), "$window")
            val room = window - 84 - 48f
            val count = (room + 14) / (width + 14)
            assertEquals(kotlin.math.round(count), count, 0.01f, "$window")
        }
    }
}
