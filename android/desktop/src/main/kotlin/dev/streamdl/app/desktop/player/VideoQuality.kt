package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.platform.KeyValueStore
import java.util.zip.GZIPInputStream

/** How much the graphics card has to do for each picture, from most to least. */
internal enum class Step { GOOD, CHEAP, LEAST }

/**
 * When the pictures of one video are made with less work: when some were dropped again and again, or
 * all came too late, although the video was in sight and playing steadily. Pictures are also dropped when another
 * program covers the window, when it changes its size, after a jump and when the computer wakes up:
 * that says nothing.
 */
internal class StepRule(start: Step) {
    var step = start
        private set
    private var from: Long? = null
    private var dropped = 0L
    private var bad = 0

    /**
     * [total]: pictures dropped so far; [behind]: seconds the picture is behind the sound (mpv drops none
     * any more when it is hopeless); [steady]: it plays, and it is in sight. True: [step] is a lower one now.
     */
    fun look(nowMs: Long, steady: Boolean, behind: () -> Double = { 0.0 }, total: () -> Long): Boolean {
        val gone = from?.let { nowMs - it }
        // (Nobody looked for long: the computer slept.)
        if (!steady || gone != null && gone > 2 * WINDOW_MS) {
            from = null
            bad = 0
            return false
        }
        if (gone != null && gone < WINDOW_MS) return false
        val before = dropped
        dropped = total()
        bad = if (gone != null && (dropped - before > MANY || behind() > LATE_S)) bad + 1 else 0
        from = nowMs
        if (bad < BAD_WINDOWS || step == Step.LEAST) return false
        step = Step.entries[step.ordinal + 1]
        from = null
        bad = 0
        return true
    }

    companion object {
        const val WINDOW_MS = 2000L

        /** More dropped pictures than this in [WINDOW_MS] can be seen. */
        private const val MANY = 3

        /** Lips and voice are apart. */
        private const val LATE_S = 0.2
        private const val BAD_WINDOWS = 3
    }
}

/**
 * How much the graphics card has to do for each picture. A strong one gets mpv's own good
 * settings. One that shares the processor's memory gets the cheap ones: on a small laptop the good
 * ones keep it busy at 90 % and more with a 4K film, and with an HD film on a 4K screen, and it drops
 * pictures; the cheap ones need 5 to 35 %. So does any with an 8K film on a 4K screen ([halved]). When pictures are dropped it goes a step down ([StepRule]).
 * On the thread of [Mpv].
 */
internal class VideoQuality(private val settings: KeyValueStore, private val property: (String) -> String?, private val set: (Map<String, String>) -> Unit) {
    private var step = Step.GOOD
    private var rule = StepRule(step)
    private var table = ""

    /** Points a second of the open video. */
    private var points = 0L

    /** Nothing covers the video, as far as that is known. Any thread. */
    @Volatile
    var inSight = true

    /** The window changed its size, or was moved to another screen. Any thread. */
    @Volatile
    var disturbed = false

    /** Points of the screen that the video is drawn into. Any thread. */
    @Volatile
    var size = 0 to 0

    private var film: MpvTrack? = null
    private var wasHalved = false
    private var spare = "auto"

    /** A video was opened, and nothing decodes it yet. */
    fun opened(tracks: List<MpvTrack>) {
        film = tracks.firstOrNull { it.kind == "video" && !it.still }
        points = film?.let { (it.width.toLong() * it.height * maxOf(it.fps, 24.0)).toLong() } ?: 0
        begin()
        use("")
        // Each picture of an 8K film is 100 MB on the card, and mpv sets 22 of them aside. These two have at most 6 to
        // look back at in such a size, and 6 are on their way to the screen: 16 are enough. (Others get 9 without these.)
        val frames = if (isHuge && film?.codec in setOf("hevc", "h264")) "0" else "auto"
        if (frames != spare) set(mapOf("hwdec-extra-frames" to frames))
        spare = frames
    }

    /** More than 4K. */
    private val isHuge get() = film?.run { width.toLong() * height > 4096 * 2400 } == true

    /**
     * An 8K film on a 4K screen: four points become one. The good way to do that is nine times the work and 700 MB
     * more on the card, and looks the same. In a smaller window the cheap one flickers.
     */
    private val halved get() = isHuge && film!!.run { width <= size.first * HALF && height <= size.second * HALF }

    private fun begin() {
        wasHalved = halved
        rule = StepRule(Step.entries.first { (it > Step.GOOD || !weakGraphics && !wasHalved) && points < tooMuch[it.ordinal] })
        go(rule.step)
    }

    /** Every [StepRule.WINDOW_MS], and whenever something changes. */
    fun look(playing: Boolean) {
        val steady = playing && inSight && !disturbed
        disturbed = false
        if (halved != wasHalved) begin()
        val down = rule.look(System.nanoTime() / 1_000_000, steady, { property("avsync")?.toDoubleOrNull() ?: 0.0 }) {
            if (Times.on) say()
            count("frame-drop-count") + count("decoder-frame-drop-count")
        }
        if (down) {
            for (more in 0..step.ordinal) tooMuch[more] = minOf(tooMuch[more], points)
            go(rule.step)
        }
        fitColours()
    }

    /** Also as soon as the video's colours are known: a change after the first picture could cost the next ones. */
    fun fitColours() = use(if (step == Step.GOOD || step == Step.CHEAP && isOnlyHalved) "" else tableFor(property))

    /** The card itself could do more. */
    private val isOnlyHalved get() = wasHalved && !weakGraphics && points < tooMuch[Step.GOOD.ordinal]

    private fun use(wanted: String) {
        if (wanted == table) return
        table = wanted
        set(mapOf("lut-type" to "conversion", "lut" to if (wanted.isEmpty()) "" else tableFile(wanted)))
    }

    /**
     * To fit the colours of an HDR film to an ordinary screen is most of the work of a weak card, and
     * the same for every picture: it is looked up in a table that mpv's own calculation filled
     * (packaging/hdr.py). "": there is none for this film and screen.
     */
    private fun tableFor(of: (String) -> String?): String = when {
        of("video-params/gamma") != "pq" || screen(of("video-target-params/gamma")) !in ORDINARY -> ""
        // (A film that says how bright each scene is: only when the card cannot do it.)
        step == Step.CHEAP && (of("video-params/scene-max-r") ?: of("video-params/max-pq-y")) != null -> ""
        else -> (of("video-params/max-luma") ?: of("video-params/max-cll"))?.toDoubleOrNull().let { brightest ->
            TABLES.firstOrNull { brightest != null && brightest <= it * 1.1 } ?: TABLES.last()
        }.toString()
    }

    /** The screen's way with brightness; before the first picture, what it was the last time. */
    private fun screen(now: String?): String? = now?.also { settings.putString(SCREEN, it) } ?: settings.getString(SCREEN)

    /** mpv reads it from the disk. (One that is full: then it is calculated.) */
    private fun tableFile(name: String): String = runCatching {
        val file = Folders.cache.resolve("hdr/$name.cube")
        file.parentFile.mkdirs()
        GZIPInputStream(javaClass.getResourceAsStream("/hdr/$name.cube.gz")!!).use { from -> file.outputStream().use(from::copyTo) }
        file.path
    }.getOrDefault("")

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
                "dropped=${of("frame-drop-count")}+${of("decoder-frame-drop-count")} behind=${of("avsync")} step=$step${if (table.isEmpty()) "" else ",table=$table"} cache=${of("demuxer-cache-duration")}s ${Times.work()}",
        )
    }

    companion object {
        /** The graphics card is part of the processor, or there is none ([isWeakGraphics]). */
        @Volatile
        var weakGraphics = false

        /** For each step but the last the points a second it was too much for, as long as the app runs. */
        private val tooMuch = longArrayOf(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)

        /** (A window with a title and the taskbar below is a little smaller than half of the film.) */
        private const val HALF = 2.25

        private const val SCREEN = "video_screen"

        /** What the picture is made for when the screen shows no HDR. */
        private val ORDINARY = setOf("gamma2.2", "srgb", "bt.1886")

        /** The brightest light in a film, in nits, that there is a table for; the last: it is not known. */
        private val TABLES = listOf(1000, 4000, 10000)

        internal val CHEAP = mapOf(
            "scale" to "bicubic_fast", "cscale" to "bilinear", "dscale" to "bilinear", "correct-downscaling" to "no",
            "linear-downscaling" to "no", "sigmoid-upscaling" to "no",
        )

        /** (Nothing of the decoder's: mpv starts it anew for that, in the middle of a video that has trouble already.) */
        internal val LEAST = mapOf("scale" to "bilinear", "framedrop" to "decoder+vo")

        /** The way back: mpv's own values. */
        internal val BACK = mapOf(
            "scale" to "lanczos", "cscale" to "", "dscale" to "hermite", "correct-downscaling" to "yes",
            "linear-downscaling" to "yes", "sigmoid-upscaling" to "yes", "framedrop" to "vo",
        )
    }
}
