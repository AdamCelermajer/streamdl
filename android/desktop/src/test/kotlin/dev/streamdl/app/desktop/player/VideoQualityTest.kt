package dev.streamdl.app.desktop.player

import dev.streamdl.app.platform.KeyValueStore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoQualityTest {
    /** A video that is looked at every quarter of a second. */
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

    /** What mpv is asked and told, of a film of [width] x [height] points. */
    private class Told(private val of: Map<String, String>) : KeyValueStore {
        val kept = HashMap<String, String?>()
        override fun getString(key: String) = kept[key]
        override fun putString(key: String, value: String?) = kept.set(key, value)
        override fun getBoolean(key: String, default: Boolean) = default
        override fun putBoolean(key: String, value: Boolean) = Unit

        val options = HashMap<String, String>()
        val quality = VideoQuality(this, of::get) { options += it }

        fun opens(width: Int = 3840, height: Int = 2160) =
            apply { quality.opened(listOf(MpvTrack(1, "video", null, null, true, null, "hevc", null, width, height, 24.0, still = false))) }
    }

    @Test
    fun aWeakCardLooksTheColoursOfAnHdrFilmUp() {
        VideoQuality.weakGraphics = true
        try {
            val film = mapOf("video-params/gamma" to "pq", "video-params/max-luma" to "1000.000000", "video-target-params/gamma" to "gamma2.2")
            fun table(film: Map<String, String>) = Told(film).opens().also { it.quality.look(playing = true) }.options["lut"].orEmpty().substringAfterLast(File.separatorChar)
            assertEquals("1000.cube", table(film))
            assertEquals("4000.cube", table(film + ("video-params/max-luma" to "2000.000000")))
            assertEquals("10000.cube", table(film - "video-params/max-luma"))
            assertEquals("", table(film + ("video-params/gamma" to "bt.1886")))
            // The screen shows HDR itself, or the film says more than the table knows.
            assertEquals("", table(film + ("video-target-params/gamma" to "pq")))
            assertEquals("", table(film + ("video-params/max-pq-y" to "0.6")))
            VideoQuality.weakGraphics = false
            assertEquals("", table(film))
        } finally {
            VideoQuality.weakGraphics = false
        }
    }

    @Test
    fun theTableOfOneFilmIsNotUsedForTheNext() {
        VideoQuality.weakGraphics = true
        try {
            val told = Told(mapOf("video-params/gamma" to "pq", "video-target-params/gamma" to "srgb")).opens()
            told.quality.look(playing = true)
            assertTrue(File(told.options.getValue("lut")).readLines().size == 33 * 33 * 33 + 1)
            assertEquals("", told.opens().options["lut"])
        } finally {
            VideoQuality.weakGraphics = false
        }
    }

    @Test
    fun beforeTheFirstPictureTheScreenIsWhatItWasTheLastTime() {
        VideoQuality.weakGraphics = true
        try {
            val told = Told(mapOf("video-params/gamma" to "pq")).opens()
            fun table() = told.quality.fitColours().let { told.options["lut"].orEmpty() }
            assertEquals("", table())
            told.kept["video_screen"] = "gamma2.2"
            assertTrue(table().isNotEmpty())
            told.kept["video_screen"] = "pq"
            assertEquals("", table())
        } finally {
            VideoQuality.weakGraphics = false
        }
    }

    @Test
    fun aGraphicsCardInTheProcessorIsAWeakOne() {
        for (name in listOf("Intel(R) UHD Graphics 620", "Intel(R) Iris(R) Xe Graphics", "Intel(R) Arc(TM) 140V GPU (16GB)", "AMD Radeon(TM) Graphics", "AMD Radeon 780M Graphics", "AMD Radeon(TM) RX Vega 10 Graphics", "Microsoft Basic Render Driver", "Qualcomm(R) Adreno(TM) X1-85 GPU")) {
            assertTrue(isWeakGraphics(name), name)
        }
        for (name in listOf("NVIDIA GeForce RTX 3060", "Intel(R) Arc(TM) A770 Graphics", "Intel(R) Arc(TM) B580 Graphics", "AMD Radeon RX 6800 XT", "Radeon (TM) RX 480 Graphics")) assertFalse(isWeakGraphics(name), name)
    }
}
