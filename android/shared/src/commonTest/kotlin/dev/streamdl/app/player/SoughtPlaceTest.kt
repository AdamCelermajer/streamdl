package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals

class SoughtPlaceTest {
    @Test
    fun aPausedVideoIsWhereItWasSentTo() {
        val place = SoughtPlace()
        assertEquals(7_000, place.at(7_000))
        place.sent(17_000, said = 7_000)
        assertEquals(17_000, place.at(7_000))
        place.sent(27_000, said = 7_000)
        assertEquals(27_000, place.at(7_000))
        // It plays: from here on the player knows.
        assertEquals(27_200, place.at(27_200))
        assertEquals(7_000, place.at(7_000))
    }

    @Test
    fun anotherVideoBeginsAtItsOwnPlace() {
        val place = SoughtPlace()
        place.sent(60_000, said = 0)
        place.forget()
        assertEquals(0, place.at(0))
    }
}
