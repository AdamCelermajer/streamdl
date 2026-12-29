package dev.streamdl.app.desktop.player.linux

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HdrScreenTest {
    private val left = WaylandScreen("DP-1", 0, 0, hdr = false)
    private val right = WaylandScreen("DP-2", 1920, 0, hdr = true)

    @Test
    fun theScreenOfTheWindowIsFoundByItsOrder() {
        // (Java's points are others where a screen is scaled.)
        val places = listOf(3840 to 0, 0 to 0)
        assertEquals(right, HdrScreen.of(listOf(right, left), places, 3840 to 0))
        assertEquals(left, HdrScreen.of(listOf(right, left), places, 0 to 0))
    }

    @Test
    fun whatIsNotCertainIsNoAnswer() {
        assertNull(HdrScreen.of(listOf(left, right), listOf(0 to 0), 0 to 0))
        assertNull(HdrScreen.of(listOf(left), listOf(0 to 0), 5 to 5))
        assertNull(HdrScreen.of(emptyList(), emptyList(), 0 to 0))
    }
}
