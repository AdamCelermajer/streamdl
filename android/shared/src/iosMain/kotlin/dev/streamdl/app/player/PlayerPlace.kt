package dev.streamdl.app.player

/**
 * Where an open player is: in its own screen, or only in the system's small window. Says what follows when that
 * changes, or when the app is left. Main thread only.
 */
internal class PlayerPlace(private val act: Act) {
    interface Act {
        /** The film goes on in the small window: the app is free for something else. */
        fun hideScreen()

        /** [done]: it is there. */
        fun showScreen(done: () -> Unit)

        /** Nobody sees the film any more. */
        fun pause()

        /** The small window is to go back into the screen. */
        fun makeFull()

        /** The film can be seen again. */
        fun seenAgain()
        fun close()
    }

    var small = false
        private set

    /** The player's own screen is there. */
    var hasScreen = true
        private set
    private var inFront = true
    private var asked = false

    /** The small window opened: [asked] by its button, or because the app was being left. [active]: the app is in use again. */
    fun opened(asked: Boolean, active: Boolean) {
        small = true
        this.asked = false
        if (!hasScreen) return
        if (asked) {
            hasScreen = false
            act.hideScreen()
        } else if (active) {
            act.makeFull()
        }
    }

    fun back(done: () -> Unit) {
        if (hasScreen) return done()
        hasScreen = true
        act.showScreen(done)
    }

    fun closed(back: Boolean) {
        val was = small
        small = false
        when {
            back -> if (!hasScreen) back {}
            // Without its screen, closing the window is closing the player.
            !hasScreen -> act.close()
            // (It never opened: the film stays where it is, unless the app was left meanwhile.)
            was || !inFront -> act.pause()
        }
    }

    /** The app is not on the screen any more. [small]: the film goes on in the small window, or will in a moment. */
    fun left(small: Boolean) {
        inFront = false
        if (!small) act.pause()
    }

    /** The app comes to the screen. */
    fun returns() {
        inFront = true
        if (!small) act.seenAgain()
    }

    /** It is in use again (also when only something of the system lay over it). The system closes no small window before. */
    fun returned() {
        if (small && hasScreen) act.makeFull()
    }

    /** The phone was locked, or unlocked, with the small window there. */
    fun hidden(on: Boolean) = if (on) act.pause() else act.seenAgain()

    /** The player has something to say or to ask, which the small window cannot. */
    fun needsScreen() {
        if (asked || !small || !inFront || hasScreen) return
        asked = true
        act.makeFull()
    }
}
