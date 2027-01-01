package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.player.SoundRule.Act
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SoundRuleTest {
    private val rule = SoundRule()
    private var now = 100_000L

    /** Looks for [ms]; the sound goes on by [speed]. Returns what was to be done, and when. */
    private fun run(ms: Long, speed: Double, steady: Boolean = true, more: Boolean = true, sound: Boolean = true, step: Long = 250): List<Pair<Act, Long>> {
        val start = now
        val acts = ArrayList<Pair<Act, Long>>()
        while (now < start + ms) {
            now += step
            at += step / 1000.0 * speed
            val act = rule.look(now, steady, at, at.takeIf { sound }) { more }
            if (act != Act.NOTHING) acts += act to now - start
        }
        return acts
    }

    private var at = 0.0

    @Test
    fun an_output_that_hangs_is_opened_anew_and_then_left() {
        assertEquals(emptyList(), run(10_000, 1.0))
        assertEquals(listOf(Act.AGAIN), run(2_250, 0.0).map { it.first })
        // It takes what fits into it, and stops again.
        assertEquals(emptyList(), run(250, 1.0))
        assertTrue(rule.doubts)
        assertEquals(listOf(Act.WITHOUT), run(2_250, 0.0).map { it.first })
    }

    @Test
    fun one_that_works_again_gets_another_chance_later() {
        run(1_000, 1.0)
        assertEquals(listOf(Act.AGAIN), run(2_250, 0.0).map { it.first })
        assertEquals(emptyList(), run(20_000, 1.0))
        assertEquals(listOf(Act.AGAIN), run(2_250, 0.0).map { it.first })
    }

    @Test
    fun what_stands_still_for_another_reason_says_nothing() {
        assertEquals(emptyList(), run(20_000, 0.0, steady = false))
        assertEquals(emptyList(), run(20_000, 0.0, more = false))
        assertEquals(emptyList(), run(20_000, 0.0, sound = false))
        // The computer slept.
        run(1_000, 1.0)
        assertEquals(emptyList(), run(60_000, 0.0, step = 60_000))
    }
}
