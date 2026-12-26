package dev.streamdl.app.desktop.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoQualityTest {
    /** A video that is looked at every quarter of a second, as the player does. */
    private class Video(start: Step = Step.GOOD) {
        val rule = StepRule(start)
        var now = 1_000_000L
        var dropped = 0L

        /** [perSecond]: pictures dropped. */
        fun plays(seconds: Int, perSecond: Int = 0, steady: Boolean = true) = apply {
            repeat(seconds * 4) { i ->
                now += 250
                if (i % 4 == 3) dropped += perSecond
                rule.look(now, steady) { dropped }
            }
        }
    }

    @Test
    fun aVideoThatPlaysWellStaysAsItIs() = assertEquals(Step.GOOD, Video().plays(600).rule.step)

    @Test
    fun picturesThatAreDroppedAgainAndAgainMakeItGoDown() {
        val video = Video().plays(10)
        assertEquals(Step.GOOD, video.plays(3, perSecond = 10).rule.step)
        assertEquals(Step.CHEAP, video.plays(5, perSecond = 10).rule.step)
        assertEquals(Step.LEAST, video.plays(13, perSecond = 10).rule.step)
        assertEquals(Step.LEAST, video.plays(60, perSecond = 10).rule.step)
    }

    @Test
    fun oneNowAndThenIsNothing() = assertEquals(Step.GOOD, Video().plays(300, perSecond = 1).rule.step)

    @Test
    fun whatIsDroppedWhileTheWindowIsCoveredDoesNotCount() {
        val video = Video().plays(20)
        repeat(20) {
            video.plays(30, perSecond = 24, steady = false)
            assertEquals(Step.GOOD, video.plays(10).rule.step)
        }
    }

    @Test
    fun norWhatIsDroppedRightAfterAJumpAResizeOrASleep() {
        val video = Video()
        repeat(20) {
            video.plays(1, steady = false).plays(4, perSecond = 20).plays(8)
            assertEquals(Step.GOOD, video.rule.step)
        }
        repeat(20) {
            // (Nobody looked: it slept, or it was paused.)
            video.now += 3_600_000
            video.dropped += 500
            video.plays(4, perSecond = 20).plays(8)
            assertEquals(Step.GOOD, video.rule.step)
        }
    }

    @Test
    fun itTriesTheStepAboveOnceMore() {
        val video = Video().plays(20, perSecond = 10).also { it.plays(5) }
        val low = video.rule.step
        assertTrue(low > Step.GOOD)
        video.plays(100)
        assertTrue(video.rule.step < low)
        assertFalse(video.rule.isSure)
        // It was too much again: that is the end of it.
        video.plays(12, perSecond = 10)
        assertEquals(low, video.rule.step)
        assertTrue(video.rule.isSure)
        assertEquals(low, video.plays(1000).rule.step)
    }

    @Test
    fun itNeverGoesAboveWhereItStarted() = assertEquals(Step.CHEAP, Video(start = Step.CHEAP).plays(1000).rule.step)

    @Test
    fun aGraphicsCardInTheProcessorIsAWeakOne() {
        for (name in listOf("Intel(R) UHD Graphics 620", "Intel(R) Iris(R) Xe Graphics", "Intel(R) Arc(TM) 140V GPU (16GB)", "AMD Radeon(TM) Graphics", "AMD Radeon 780M Graphics", "AMD Radeon(TM) RX Vega 10 Graphics", "Microsoft Basic Render Driver", "Qualcomm(R) Adreno(TM) X1-85 GPU")) {
            assertTrue(isWeakGraphics(name), name)
        }
        for (name in listOf("NVIDIA GeForce RTX 3060", "Intel(R) Arc(TM) A770 Graphics", "Intel(R) Arc(TM) B580 Graphics", "AMD Radeon RX 6800 XT", "Radeon (TM) RX 480 Graphics")) assertFalse(isWeakGraphics(name), name)
    }
}
