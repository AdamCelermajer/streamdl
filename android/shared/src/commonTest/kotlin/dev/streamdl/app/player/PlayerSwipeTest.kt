package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerSwipeTest {
    private val hour = 3_600_000L

    private fun swipe(x: Float = 300f, y: Float = 400f, position: Long = 600_000, duration: Long = hour, volume: Float? = 0.5f) =
        PlayerSwipe(x, y, 2000f, 1000f, 2f, SwipeStart(position, duration, brightness = 0.5f, volume = volume))

    /** The first movement only tells what it is. */
    private fun PlayerSwipe.across(dx: Float) = run { move(20f * if (dx < 0) -1 else 1, 3f); move(dx + 20f * if (dx < 0) -1 else 1, 90f) } as Swipe.Seek

    @Test
    fun aShortSlideIsExactAndALongOneGoesFar() {
        assertEquals(0, (swipe().move(20f, 3f) as Swipe.Seek).byMs)
        assertTrue(swipe().across(100f).byMs in 2_500..4_000)
        assertTrue(swipe().across(1000f).byMs in 80_000..120_000)
        assertEquals(600_000, swipe().across(2000f).byMs)
        assertEquals(-swipe().across(400f).byMs, swipe().across(-400f).byMs)
    }

    @Test
    fun itStaysInTheVideo() {
        assertEquals(Swipe.Seek(0, -5_000, hour), swipe(position = 5_000).across(-1500f))
        assertEquals(hour, swipe(position = hour - 1_000).across(1500f).toMs)
        // A clip of 40 s: not over all of it at once.
        assertEquals(20_000, swipe(position = 0, duration = 40_000).across(2000f).toMs)
        assertNull(swipe(duration = 0).move(50f, 0f))
    }

    @Test
    fun upIsMore() {
        fun up(s: PlayerSwipe, by: Float) = run { s.move(1f, -20f); s.move(500f, -20f - by) }
        assertEquals(Swipe.Brightness(0.75f), up(swipe(x = 300f), 175f))
        assertEquals(Swipe.Volume(0.25f), up(swipe(x = 1500f), -175f))
        assertEquals(Swipe.Volume(1f), up(swipe(x = 1500f, y = 900f), 800f))
        assertEquals(Swipe.Brightness(0f), up(swipe(x = 300f), -500f))
        // No volume to set: the brightness everywhere.
        assertEquals(Swipe.Brightness(0.75f), up(swipe(x = 1500f, volume = null), 175f))
    }

    @Test
    fun theEdgesAreTheSystems() {
        for ((x, y) in listOf(10f to 400f, 1990f to 400f, 900f to 10f, 900f to 990f)) {
            assertNull(swipe(x, y).move(100f, 0f))
            assertNull(swipe(x, y).move(0f, 100f))
        }
    }
}
