package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Times
import dev.streamdl.app.platform.Platform

/**
 * How much the graphics card has to do for each picture. A strong one gets mpv's own good
 * settings; one that shares the processor's memory gets the cheap ones for large videos, where
 * nobody sees the difference; and when pictures are dropped it goes a step down, and remembers.
 * On the thread of [Mpv].
 */
internal class VideoQuality(private val property: (String) -> String?, private val set: (Map<String, String>) -> Unit) {
    private enum class Step { GOOD, CHEAP, LEAST }

    private val settings = Platform.current.settings("player")
    private var step = Step.GOOD
    private var dropped = 0L
    private var looks = 0
    private var bad = 0

    /** A video was opened. */
    fun opened(tracks: List<MpvTrack>) {
        dropped = 0
        looks = 0
        bad = 0
        val video = tracks.firstOrNull { it.kind == "video" && !it.still } ?: return
        val large = video.width.toLong() * video.height * maxOf(video.fps, 24.0) > LARGE
        val learned = settings.getString(KEY)?.let { name -> Step.entries.firstOrNull { it.name == name } } ?: Step.GOOD
        go(if (large) maxOf(learned, if (weakGraphics) Step.CHEAP else Step.GOOD) else Step.GOOD)
    }

    /** Every quarter of a second. */
    fun look(playing: Boolean) {
        if (!playing) {
            // (After a jump some are always dropped.)
            looks = 0
            return
        }
        if (++looks % LOOKS != 0) return
        val now = count("frame-drop-count") + count("decoder-frame-drop-count")
        val more = now - dropped
        dropped = now
        if (Times.on) say()
        // (The first look only counts what was before.)
        if (looks == LOOKS) return
        bad = if (more > MANY) bad + 1 else 0
        if (bad < 2 || step == Step.LEAST) return
        bad = 0
        go(Step.entries[step.ordinal + 1])
        settings.putString(KEY, step.name)
    }

    private fun count(name: String) = property(name)?.toLongOrNull() ?: 0

    private fun go(to: Step) {
        if (to == step) return
        if (to < step) set(BACK)
        step = to
        if (to >= Step.CHEAP) set(CHEAP)
        if (to >= Step.LEAST) set(LEAST)
    }

    /** What is really in use, for measuring. No address, no name. */
    private fun say() {
        fun of(name: String) = property(name) ?: "-"
        System.err.println(
            "VIDEO hwdec=${of("hwdec-current")} vo=${of("current-vo")}/${of("current-gpu-context")} codec=${of("video-format")} " +
                "in=${of("video-params/w")}x${of("video-params/h")},${of("video-params/hw-pixelformat").takeIf { it != "-" } ?: of("video-params/pixelformat")},${of("video-params/gamma")} " +
                "out=${of("osd-width")}x${of("osd-height")},${of("video-target-params/gamma")} fps=${of("estimated-vf-fps")}/${of("container-fps")} " +
                "dropped=${of("frame-drop-count")}+${of("decoder-frame-drop-count")} late=${of("vo-delayed-frame-count")} step=$step cache=${of("demuxer-cache-duration")}s",
        )
    }

    companion object {
        /** The graphics card is part of the processor (the window finds out: [isWeak]). */
        @Volatile
        var weakGraphics = false

        /** By what the system calls it. */
        fun isWeak(name: String): Boolean = Regex("intel|\\buhd\\b|iris|radeon(\\(tm\\)|™)? graphics|vega \\d+ graphics|basic render|llvmpipe|adreno", RegexOption.IGNORE_CASE).containsMatchIn(name) &&
            !Regex("\\barc\\b.*\\d", RegexOption.IGNORE_CASE).containsMatchIn(name)

        private const val KEY = "video_step"

        /** Points a second; more than a full HD video has. */
        private const val LARGE = 1920L * 1200 * 31

        /** One look in so many counts, about every 2 s. */
        private const val LOOKS = 8

        /** More dropped pictures than this in 2 s can be seen. */
        private const val MANY = 3

        private val CHEAP = mapOf(
            "scale" to "bilinear", "cscale" to "bilinear", "dscale" to "bilinear", "dither" to "no", "correct-downscaling" to "no",
            "linear-downscaling" to "no", "sigmoid-upscaling" to "no", "hdr-compute-peak" to "no",
        )
        private val LEAST = mapOf("vd-lavc-fast" to "yes", "vd-lavc-skiploopfilter" to "nonref", "framedrop" to "decoder+vo")

        /** The way back: mpv's own values. */
        private val BACK = mapOf(
            "scale" to "lanczos", "cscale" to "", "dscale" to "hermite", "dither" to "fruit", "correct-downscaling" to "yes",
            "linear-downscaling" to "yes", "sigmoid-upscaling" to "yes", "hdr-compute-peak" to "auto",
            "vd-lavc-fast" to "no", "vd-lavc-skiploopfilter" to "default", "framedrop" to "vo",
        )
    }
}
