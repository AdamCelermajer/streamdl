package dev.streamdl.app.desktop.player

/**
 * When the sound output has stopped taking sound. mpv goes by the sound, so the picture stands still
 * with it, for ever, although all of the film is there. (A loudspeaker that was switched off, or a
 * driver that hangs: the system still calls it ready.)
 */
internal class SoundRule {
    enum class Act { NOTHING, /** Opened anew it may work. */ AGAIN, /** It does not: the film goes on without sound. */ WITHOUT }

    private var place: Pair<Double?, Double>? = null
    private var since = 0L
    private var looked = 0L
    private var begun: Long? = null
    private var again: Long? = null

    /** It stands still, or has not been open for long: worth looking more often. */
    var doubts = false
        private set

    /**
     * [steady]: it should be playing; [picture] and [sound]: where they are (s), null without;
     * [hasMore]: there is something to play. That is only asked when it matters.
     */
    fun look(nowMs: Long, steady: Boolean, picture: Double?, sound: Double?, hasMore: () -> Boolean): Act {
        val gone = nowMs - looked
        looked = nowMs
        val new = nowMs - (begun ?: nowMs.also { begun = it }) < SURE_MS / 2
        val recent = again?.let { nowMs - it < SURE_MS } == true
        if (!steady || sound == null || gone > ASLEEP_MS || place != picture to sound) {
            place = if (steady && sound != null) picture to sound else null
            since = nowMs
            doubts = recent || new
            return Act.NOTHING
        }
        doubts = true
        if (nowMs - since < STILL_MS || !hasMore()) return Act.NOTHING
        since = nowMs
        if (recent) return Act.WITHOUT
        again = nowMs
        return Act.AGAIN
    }

    fun forget() {
        place = null
        begun = null
        again = null
        doubts = false
    }

    companion object {
        const val STILL_MS = 1900L

        /** One that was opened anew, and stops again in this time, is broken. (It takes a little before it stops.) */
        const val SURE_MS = 15_000L

        /** Nobody looked for long: the computer slept. */
        private const val ASLEEP_MS = 4_000L
    }
}
