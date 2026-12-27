package dev.streamdl.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A decoder that needs so and so many ms for a picture, and is up to [AHEAD] pictures ahead. */
class PaceTest {
    private class Run(val pace: Pace, val costMs: (step: Int, atMs: Long) -> Double) {
        var changes = 0
        var lateAfter = 0
        val steps = ArrayList<Int>()

        fun play(seconds: Int, countLateFromMs: Long = 0) {
            val every = 1000.0 / 24
            var ready = 0.0
            val done = ArrayDeque<Double>()
            for (i in 0 until seconds * 24) {
                // It starts on this one when the one AHEAD places before it was shown.
                val start = maxOf(ready, (i - AHEAD) * every)
                ready = start + costMs(pace.step, start.toLong())
                val due = i * every + 200
                done += ready
                val early = due - ready
                if (early < -500) ready = due // (the player jumps to a key frame)
                if (early < -30 && due > countLateFromMs) lateAfter++
                if (pace.picture((early * 1000).toLong(), due.toLong())) changes++
                steps += pace.step
            }
        }
    }

    @Test
    fun `a fast device leaves nothing out`() {
        val run = Run(Pace(3)) { _, _ -> 10.0 }
        run.play(120)
        assertEquals(0, run.changes)
    }

    @Test
    fun `a slow one leaves out what it must, and stays there`() {
        // Whole pictures: 60 ms, too slow for 41.7; step 1: 52, step 2: 38.
        val run = Run(Pace(3)) { step, _ -> listOf(60.0, 52.0, 38.0, 25.0)[step] }
        run.play(900, countLateFromMs = 15_000)
        assertEquals(2, run.steps.last { true }.coerceIn(1, 2))
        assertTrue("${run.changes} changes in 15 minutes", run.changes <= 14)
        assertTrue("${run.lateAfter} late", run.lateAfter <= 60)
    }

    @Test
    fun `after a hard scene the whole picture is back`() {
        val run = Run(Pace(3)) { step, at -> if (at in 60_000..90_000) listOf(60.0, 52.0, 38.0, 25.0)[step] else 15.0 }
        run.play(240)
        assertTrue(run.steps.any { it == 2 })
        assertEquals(0, run.steps.last())
    }

    private companion object {
        const val AHEAD = 6
    }
}
