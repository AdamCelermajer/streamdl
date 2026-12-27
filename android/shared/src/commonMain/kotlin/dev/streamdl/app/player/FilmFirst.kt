package dev.streamdl.app.player

import dev.streamdl.app.bridge.Playing
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.monotonicMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Downloads make room for the film, but only for one that needs it: one that has run empty, or whose
 * reserve is under a third of what it was. Then it has the whole line until it is over or was paused
 * for a while. [always]: from its start. One for each player, main thread only.
 */
internal class FilmFirst(
    private val always: Boolean,
    private val clock: () -> Long = ::monotonicMillis,
    private val tell: (Playing) -> Unit = PlayingNow::tell,
) {
    private var said = Playing.NOTHING
    private var needsAll = always

    /** It has played since it was opened, or since a jump. */
    private var settled = false
    private var jumpedAt = clock()
    private var mostMs = 0L
    private var lastMs = 0L
    private var shortSince: Long? = null
    private var pausedSince: Long? = null

    /** Another film is opened. */
    fun begin() {
        needsAll = always
        pausedSince = null
        jumped()
    }

    /** What is loaded counts from another place now. */
    fun jumped() {
        settled = false
        jumpedAt = clock()
        mostMs = 0
        shortSince = null
    }

    /**
     * About once a second. [plays]: it is not paused; [waits]: it stands still until more is there.
     * [reserveMs]: what is loaded and not played yet, [loads]: more is on its way (else it is full,
     * or the end is there).
     */
    fun look(plays: Boolean, waits: Boolean, reserveMs: Long = 0, loads: Boolean = false) {
        val now = clock()
        if (!plays) {
            shortSince = null
            val since = pausedSince ?: now.also { pausedSince = it }
            if (now - since >= PAUSED_MS) end()
            return
        }
        pausedSince = null
        // No film plays that fast.
        if (lastMs - reserveMs > JUMP_MS) jumped()
        lastMs = reserveMs
        mostMs = maxOf(mostMs, reserveMs)
        // (A player says a little later that it looks for the new place.)
        if (!waits && now - jumpedAt >= SETTLES_MS) settled = true
        if (waits || loads && reserveMs < mostMs / 3) {
            val since = shortSince ?: now.also { shortSince = it }
            // (A server can take a while to answer: that is not the line.)
            if (now - since >= if (settled) SHORT_MS else START_MS) needsAll = true
        } else {
            shortSince = null
        }
        say(if (needsAll) Playing.NEEDS_ALL else Playing.FILM)
    }

    /** It is over, or the player closes. */
    fun end() {
        needsAll = always
        say(Playing.NOTHING)
    }

    private fun say(playing: Playing) {
        if (playing == said) return
        said = playing
        tell(playing)
    }

    private companion object {
        const val SHORT_MS = 3_000L
        const val START_MS = 10_000L
        const val SETTLES_MS = 2_000L
        const val JUMP_MS = 5_000L
        const val PAUSED_MS = 30_000L
    }
}

/** Tells the core what plays, off the main thread and in order. Only the last word counts. */
private object PlayingNow {
    private val now = MutableStateFlow(Playing.NOTHING)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            now.collect { playing -> runCatching { CoreProvider.await().setPlaying(playing) } }
        }
    }

    fun tell(playing: Playing) {
        now.value = playing
    }
}
