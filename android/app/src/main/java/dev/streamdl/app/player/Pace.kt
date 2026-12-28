package dev.streamdl.app.player

/**
 * How much of its work a decoder on the processor leaves out, so that a film runs through on a slow device: a [step] more when
 * pictures come too late or soon will, one less after a while without trouble. Going back too early is noticed (the trouble is there
 * again at once), and the next try waits longer. Step by step what is left out is seen more: see [Film.speed].
 */
class Pace(private val last: Int) {
    var step = 0
        private set

    private var late = 0
    private var fewest = Int.MAX_VALUE
    private var sinceMs = NEVER
    private var changedMs = NEVER
    private var calmMs = CALM_MS

    /** After a start or a jump the first pictures are late on any device. */
    fun restart(nowMs: Long) {
        late = 0
        fewest = Int.MAX_VALUE
        sinceMs = nowMs + SETTLES_MS
    }

    /**
     * A picture is due in [earlyUs] (below 0: it was due before), and [ahead] of the [room] places for more behind it are full.
     * True if [step] is another one now. Whole pictures are left out only when some were late: that is seen most.
     */
    fun picture(earlyUs: Long, ahead: Int, room: Int, nowMs: Long): Boolean {
        if (sinceMs == NEVER) restart(nowMs)
        if (nowMs < sinceMs) return false
        val few = ahead * 3 < room
        if (!few) fewest = Int.MAX_VALUE
        // (Few, but more than there were: it is catching up.)
        if (earlyUs < -LATE_US || few && ahead <= fewest && step < WHOLE) late++
        if (late >= TOO_MANY && step < last) {
            if (changedMs != NEVER && nowMs - changedMs < BACK_TOO_EARLY_MS && wentBack) calmMs = minOf(calmMs * 2, LONGEST_CALM_MS)
            return change(minOf(step + if (earlyUs < -VERY_LATE_US) 2 else 1, last), nowMs).also { fewest = ahead }
        }
        if (nowMs - sinceMs >= (if (late > 0) WINDOW_MS else calmMs)) {
            if (late == 0 && step > 0) return change(step - 1, nowMs)
            late = 0
            sinceMs = nowMs
        }
        return false
    }

    private var wentBack = false

    private fun change(to: Int, nowMs: Long): Boolean {
        wentBack = to < step
        step = to
        changedMs = nowMs
        late = 0
        // What is decoded already was decoded in the old way.
        sinceMs = nowMs + TAKES_EFFECT_MS
        return true
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val WHOLE = 2               // up to this step no picture is left out
        const val LATE_US = 15_000L
        const val VERY_LATE_US = 250_000L
        const val TOO_MANY = 3
        const val WINDOW_MS = 1_000L
        const val SETTLES_MS = 1_000L
        const val TAKES_EFFECT_MS = 700L
        const val CALM_MS = 10_000L
        const val LONGEST_CALM_MS = 640_000L
        const val BACK_TOO_EARLY_MS = 20_000L // (what was decoded ahead hides it for a while)
    }
}
