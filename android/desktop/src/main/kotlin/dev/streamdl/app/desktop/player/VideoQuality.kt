package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Times
import dev.streamdl.app.platform.Platform

/** How much the graphics card has to do for each picture, from most to least. */
internal enum class Step { GOOD, CHEAP, LEAST }

/**
 * When the pictures of one video are made with less work: when some were dropped again and again
 * although the video was in sight and had been playing steadily. Pictures are also dropped when
 * another program covers the window, when the window changes its size, after a jump and when the
 * computer wakes up: that says nothing. After a good while it tries the step above once more.
 */
internal class StepRule(val start: Step, private val weakest: Step = Step.LEAST) {
    var step = start
        private set

    /** The step above was tried again, and it was too much. */
    var isSure = false
        private set

    private var steadySince: Long? = null
    private var lastLook = 0L
    private var from = 0L
    private var dropped = 0L
    private var bad = 0
    private var goodSince = 0L
    private var triedAgain = false

    /** [total]: pictures dropped so far; [steady]: it plays, and it is in sight. True: [step] is another one now. */
    fun look(nowMs: Long, total: Long, steady: Boolean): Boolean {
        val gap = nowMs - lastLook
        lastLook = nowMs
        if (!steady) {
            steadySince = null
            return false
        }
        val since = steadySince
        if (since == null || gap > GAP_MS) {
            settle(nowMs)
            return false
        }
        if (nowMs - since < SETTLE_MS) {
            from = nowMs
            dropped = total
            return false
        }
        if (nowMs - from < WINDOW_MS) return false
        val more = total - dropped
        from = nowMs
        dropped = total
        if (more > 0) goodSince = nowMs
        bad = if (more > MANY) bad + 1 else 0
        if (bad >= BAD_WINDOWS && step < weakest) {
            if (triedAgain) isSure = true
            step = Step.entries[step.ordinal + 1]
        } else if (step > start && !triedAgain && nowMs - goodSince > GOOD_MS) {
            triedAgain = true
            step = Step.entries[step.ordinal - 1]
        } else {
            return false
        }
        settle(nowMs)
        return true
    }

    private fun settle(nowMs: Long) {
        steadySince = nowMs
        goodSince = nowMs
        bad = 0
    }

    private companion object {
        /** So long nothing counts after anything that can disturb it. */
        const val SETTLE_MS = 5000L
        const val WINDOW_MS = 2000L

        /** Longer between two looks: it was paused, or the computer slept. */
        const val GAP_MS = 2000L

        /** More dropped pictures than this in [WINDOW_MS] can be seen. */
        const val MANY = 3
        const val BAD_WINDOWS = 3
        const val GOOD_MS = 90_000L
    }
}

/**
 * How much the graphics card has to do for each picture. A strong one gets mpv's own good
 * settings; one that shares the processor's memory gets the cheap ones for large videos, where
 * nobody sees the difference; and when pictures are dropped it goes a step down ([StepRule]).
 * On the thread of [Mpv].
 */
internal class VideoQuality(private val property: (String) -> String?, private val set: (Map<String, String>) -> Unit) {
    private val settings = Platform.current.settings("player")
    private var step = Step.GOOD
    private var rule = StepRule(Step.GOOD)
    private var looks = 0

    /** Nothing covers the video, as far as that is known. Any thread. */
    @Volatile
    var inSight = true

    /** The window changed its size, or was moved to another screen. Any thread. */
    @Volatile
    var disturbed = false

    /** A video was opened. */
    fun opened(tracks: List<MpvTrack>) {
        looks = 0
        val video = tracks.firstOrNull { it.kind == "video" && !it.still }
        val large = video != null && video.width.toLong() * video.height * maxOf(video.fps, 24.0) > LARGE
        val needed = settings.getString(KEY)?.let { name -> Step.entries.firstOrNull { it.name == name } } ?: Step.GOOD
        rule = StepRule(if (large) maxOf(needed, if (weakGraphics) Step.CHEAP else Step.GOOD) else Step.GOOD)
        go(rule.step)
    }

    /** Every quarter of a second. */
    fun look(playing: Boolean) {
        if (Times.on && playing && ++looks % SAY_EVERY == 0) say()
        val steady = playing && inSight && !disturbed
        disturbed = false
        // (Both are cheap to ask for, but it is still not done for nothing.)
        val total = if (steady) count("frame-drop-count") + count("decoder-frame-drop-count") else 0
        if (!rule.look(System.nanoTime() / 1_000_000, total, steady)) return
        go(rule.step)
        // Large videos start there the next time.
        if (rule.isSure && rule.step == Step.CHEAP) settings.putString(KEY, rule.step.name)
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
                "dropped=${of("frame-drop-count")}+${of("decoder-frame-drop-count")} late=${of("vo-delayed-frame-count")} step=$step${if (inSight) "" else ",covered"} cache=${of("demuxer-cache-duration")}s ${Times.work()}",
        )
    }

    companion object {
        /** The graphics card is part of the processor, or there is none ([isWeakGraphics]). */
        @Volatile
        var weakGraphics = false

        private const val KEY = "video_step"

        /** Points a second; more than a full HD video has. */
        private const val LARGE = 1920L * 1200 * 31

        /** Looks between two lines of [say], about 2 s. */
        private const val SAY_EVERY = 8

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
