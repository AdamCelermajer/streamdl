package dev.streamdl.app.desktop.player

import java.io.File
import kotlin.math.abs

/** Subtitles of a disc are finished pictures, made for 1080 lines: on a larger screen they are blurred. Text is drawn as sharp as the screen is. */
internal val MpvTrack.isPicture: Boolean get() = codec in PICTURES

private val PICTURES = setOf("hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub")

/** Among the subtitles of the video, the text that says the same as [shown]. */
internal fun textInstead(shown: MpvTrack, all: List<MpvTrack>): MpvTrack? =
    if (!shown.isPicture) null
    else all.filter { it.kind == "sub" && it.file == null && !it.isPicture && it.language == shown.language && it.forced == shown.forced }.minByOrNull { it.hearing != shown.hearing }

/**
 * Whether a subtitle file was made for this very version of the film: its lines begin when those of the video do. One for
 * another version comes too early or too late, and nobody wants that for sharper letters.
 */
internal class SameTimes(private val starts: LongArray) {
    private var right = 0
    private var wrong = 0
    private var last = -1L

    /** A line of the video begins at [ms]. True: the file fits; false: it does not; null: not known yet. */
    fun line(ms: Long): Boolean? {
        if (ms != last) {
            last = ms
            if (near(ms)) right++ else wrong++
        }
        return if (wrong > MOST_WRONG) false else if (right >= ENOUGH) true else null
    }

    private fun near(ms: Long): Boolean {
        val at = starts.binarySearch(ms).let { if (it < 0) -it - 1 else it }
        return listOf(at - 1, at).any { it in starts.indices && abs(starts[it] - ms) <= NEAR_MS }
    }

    companion object {
        private const val NEAR_MS = 200L
        private const val ENOUGH = 4
        private const val MOST_WRONG = 1

        fun of(file: File): SameTimes = SameTimes(startsOf(file.readText()))

        /** When the lines of a subtitle file begin (SRT, WebVTT, ASS). */
        internal fun startsOf(text: String): LongArray = START.findAll(text).map { found ->
            val (hours, minutes, seconds, part) = found.destructured
            ((hours.toLongOrNull() ?: 0) * 60 + minutes.toLong()) * 60_000 + seconds.toLong() * 1000 + part.padEnd(3, '0').toLong()
        }.sorted().toList().toLongArray()

        private val START = Regex("(?m)^(?:Dialogue: *[^,\\n]*, *)?(?:(\\d{1,3}):)?(\\d{1,2}):(\\d{2})[.,](\\d{2,3})(?= *-->|,)")
    }
}
