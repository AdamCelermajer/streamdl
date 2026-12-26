package dev.streamdl.app.ui.desk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeskTest {
    /** Items of 100, 10 apart, the first in sight at [from]. */
    private fun items(from: Int, count: Int) = (0 until count).map { from + it * 110 to 100 }

    @Test
    fun theArrowForwardStartsWithTheFirstItemThatWasCut() {
        // Whole up to 430; the fifth starts at 440 and ends at 540.
        assertEquals(440, sidePage(items(0, 5), room = 500, spacing = 10, forward = true))
    }

    @Test
    fun theArrowBackEndsWithTheLastItemThatWasCut() {
        // One of them ends at 60: that place comes to the end of the row.
        assertEquals(60 - 500, sidePage(items(-40, 5), room = 500, spacing = 10, forward = false))
        // None is cut: the one before the first comes to the end.
        assertEquals(-10 - 500, sidePage(items(0, 5), room = 500, spacing = 10, forward = false))
    }

    @Test
    fun theArrowsPassAnItemLongerThanTheRow() {
        assertEquals(500, sidePage(listOf(0 to 900), room = 500, spacing = 10, forward = true))
        assertTrue(sidePage(listOf(-300 to 900), room = 500, spacing = 10, forward = false) < 0)
        assertEquals(0, sidePage(emptyList(), room = 500, spacing = 10, forward = true))
    }

    @Test
    fun theBarShowsHowMuchIsInSightAndWhere() {
        assertEquals(Thumb(0f, 50f), thumbOf(content = 1000f, view = 500f, at = 0f, track = 100f, least = 20f))
        assertEquals(Thumb(50f, 50f), thumbOf(content = 1000f, view = 500f, at = 500f, track = 100f, least = 20f))
        assertNull(thumbOf(content = 500f, view = 500f, at = 0f, track = 100f, least = 20f))
    }

    @Test
    fun theBarOfAVeryLongPageCanStillBeHeld() {
        val thumb = assertNotNull(thumbOf(content = 100_000f, view = 500f, at = 99_500f, track = 100f, least = 20f))
        assertEquals(Thumb(80f, 20f), thumb)
    }

    @Test
    fun itemsNotSeenYetCountWithTheAverage() {
        val sizes = SeenSizes()
        sizes.seen(10, listOf(0 to 300, 1 to 100))
        assertEquals(10 * 200f, sizes.length(spacing = 0))
        assertEquals(300f, sizes.start(1, spacing = 0))
        assertEquals(600f, sizes.start(3, spacing = 0))
        assertEquals(1 to 50, sizes.find(350f, spacing = 0))
        assertEquals(9 to 0, sizes.find(1_000_000f, spacing = 0))
    }

    @Test
    fun aListOfAnotherLengthIsMeasuredAnew() {
        val sizes = SeenSizes()
        sizes.seen(10, listOf(0 to 300))
        sizes.seen(2, listOf(0 to 100, 1 to 100))
        assertEquals(210f, sizes.length(spacing = 10))
    }

    @Test
    fun postersGrowWithTheWindowOnlyOnAComputer() {
        assertEquals(116, posterDp(desk = false, window = 1920))
        assertTrue(posterDp(desk = true, window = 500) < posterDp(desk = true, window = 1280))
        assertTrue(posterDp(desk = true, window = 1280) < posterDp(desk = true, window = 1920))
    }
}
