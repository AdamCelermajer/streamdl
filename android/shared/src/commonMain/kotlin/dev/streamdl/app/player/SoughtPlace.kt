package dev.streamdl.app.player

/**
 * Where the video is, for a player that tells a new place only once it plays there (VLC): until then it is where it
 * was sent to. So a paused video can be moved several times, and closing it keeps the place.
 */
internal class SoughtPlace {
    private var to: Long? = null
    private var from = 0L

    /** Sent to [ms], while the player says [said]. */
    fun sent(ms: Long, said: Long) {
        to = ms
        from = said
    }

    /** The place, when the player says [said]. */
    fun at(said: Long): Long {
        if (said != from) to = null
        return to ?: said
    }

    /** Another video. */
    fun forget() {
        to = null
    }
}
