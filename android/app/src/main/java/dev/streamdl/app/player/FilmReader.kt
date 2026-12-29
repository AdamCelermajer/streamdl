package dev.streamdl.app.player

import java.io.IOException
import java.io.InterruptedIOException

/**
 * What the core does for the film of a player (`rust/bridge/src/play/android.rs`). It loads by itself, up to `ahead` bytes
 * from where was read last, outside the Java heap, and keeps `behind` of what was read. `film`: the number [open] gave.
 */
internal interface FilmCore {
    /** Asks the server. [headers]: lines of "Name: value". 0: not a link for this. */
    fun open(url: ByteArray, headers: ByteArray, ahead: Long, behind: Long): Long

    /** [WAITS] (after [ms]), [FILM], or why it is none. */
    fun answer(film: Long, ms: Int): Int
    fun length(film: Long): Long

    /** The address the link has led to, a line break, and the content type. */
    fun about(film: Long): String

    /** How many bytes from [at] on it has put into [into]; [WAITS] after [ms] without any, or one of the other numbers. */
    fun read(film: Long, at: Long, into: ByteArray, offset: Int, max: Int, ms: Int): Int

    /** How long the film is: how fast it has to come follows from that. */
    fun lasts(film: Long, secs: Double)

    /** There is as much as is played in [secs], or as much as can be. */
    fun holds(film: Long, secs: Double): Boolean

    /** How many times faster than it plays it comes in, as it was measured last. 0: not known (yet). */
    fun pace(film: Long): Double

    /** How long the link and the server took, how fast it comes, and what went wrong: one line for the log, without any address. */
    fun tale(film: Long): String
    fun room(film: Long, ahead: Long, behind: Long)

    /** A read that waits ends at once, and all memory is given back. */
    fun close(film: Long)

    companion object {
        const val WAITS = 0
        const val FILM = 1
        const val END = -1
        const val CLOSED = -2
        const val NOT_FOR_THIS = -3
        const val LOST = -4
        const val SILENT = -5

        /** And above it the status of the server's answer. */
        const val REFUSED = -1000
    }
}

internal object FilmBytes : FilmCore {
    /** Not there: a build without native code. */
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("stremio_bridge")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external override fun open(url: ByteArray, headers: ByteArray, ahead: Long, behind: Long): Long
    external override fun answer(film: Long, ms: Int): Int
    external override fun length(film: Long): Long
    external override fun about(film: Long): String
    external override fun read(film: Long, at: Long, into: ByteArray, offset: Int, max: Int, ms: Int): Int
    external override fun lasts(film: Long, secs: Double)
    external override fun holds(film: Long, secs: Double): Boolean
    external override fun pace(film: Long): Double
    external override fun tale(film: Long): String
    external override fun room(film: Long, ahead: Long, behind: Long)
    external override fun close(film: Long)
}

/** The server did not answer, or broke off. [silent]: it was waited for. */
internal class FilmLostException(val silent: Boolean) : IOException("no answer")

/** The server refused, with this status. */
internal class FilmRefusedException(val status: Int) : IOException("status $status")

/**
 * The film of one player, read by the core. The server is asked for it with [ask], before the player opens it, or long before
 * that with [warm]; [close] gives everything back, and it is asked again if the player opens it once more.
 *
 * [room]: how much memory it may have now, in bytes, beside what it has already. [isMemoryLow]: asked now and then.
 */
internal class FilmReader(
    private val url: String,
    private val headers: List<Pair<String, String>>,
    private val core: FilmCore = FilmBytes,
    private val isMemoryLow: () -> Boolean = { false },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
    private val room: () -> Long,
) {
    private var film = 0L
    private var isWarm = false
    private var leaves = false
    private var over = false
    private var limit = Long.MAX_VALUE

    /** The most it was ever allowed. */
    private var full = 0L

    /** Memory was short; when that was last, how long it has to be over, and whether [limit] has grown since. */
    private var shrunk = false
    private var shortAt = 0L
    private var calmMs = CALM_MS
    private var grew = false
    private var hidden = false
    private var secs = 0.0
    private var lookedAt = clock()

    /** For the log: when it was asked for ahead, when it was opened, and how often it was told how it goes. */
    private var warmedAt = 0L
    private var openedAt = 0L
    private var told = 0

    /** The core reads it: what is loaded ahead lies there. */
    @Volatile var isRead = false
        private set

    /** Any thread. */
    @Synchronized fun ask() {
        if (isWarm) {
            isWarm = false
            val answer = core.answer(film, 0)
            if (answer == FilmCore.WAITS || answer == FilmCore.FILM) {
                log("the film was asked for ${clock() - warmedAt} ms ahead")
                allow(minOf(limit, room()))
                return setRoom()
            }
            // It went wrong when nobody was waiting for it: that is as if it had not been asked for.
            core.close(film)
            film = 0
        }
        if (film != 0L || leaves || over) return
        allow(minOf(limit, room()))
        send(limit)
    }

    private fun allow(bytes: Long) {
        limit = bytes
        full = maxOf(full, bytes)
    }

    /**
     * It may be played soon: the server is asked now, and the core gets its first part and its index. That is all it loads, and
     * all the memory it takes, until somebody reads it.
     */
    @Synchronized fun warm() {
        if (film != 0L || leaves || over) return
        send(minOf(room(), LITTLE))
        warmedAt = clock()
        isWarm = film != 0L
    }

    private fun send(room: Long) {
        val lines = headers.joinToString("") { (name, value) -> "$name: $value\n" }
        secs = 0.0
        val (ahead, behind) = parts(room)
        film = core.open(url.toByteArray(), lines.toByteArray(), ahead, behind)
        leaves = film == 0L
    }

    /** Waits for the film. 0: the core does not read this one, and is not asked again. */
    fun open(): Long {
        ask()
        val film = synchronized(this) { if (over) throw InterruptedIOException() else film }
        if (film == 0L) return 0
        while (true) {
            when (val answer = core.answer(film, WAIT_MS)) {
                FilmCore.FILM -> {
                    isRead = true
                    if (openedAt == 0L) {
                        openedAt = clock()
                        tell(film)
                    }
                    return film
                }
                FilmCore.WAITS -> checkInterrupted()
                FilmCore.CLOSED -> throw InterruptedIOException()
                else -> {
                    leave(film)
                    // It was waited for as long as it goes: nobody else will be answered now.
                    if (answer == FilmCore.SILENT) throw FilmLostException(silent = true)
                    return 0
                }
            }
        }
    }

    /** At least one byte of [film] from [at] on, or [FilmCore.END]. */
    fun read(film: Long, at: Long, into: ByteArray, offset: Int, max: Int): Int {
        if (clock() - lookedAt > LOOK_MS) {
            lookedAt = clock()
            if (told < TOLD_MS.size && clock() - openedAt >= TOLD_MS[told]) {
                told++
                tell(film)
            }
            if (isMemoryLow()) shrink() else grow()
        }
        while (true) {
            val n = core.read(film, at, into, offset, max, WAIT_MS)
            when {
                n > 0 || n == FilmCore.END -> return n
                n == FilmCore.WAITS -> checkInterrupted()
                n == FilmCore.CLOSED -> throw InterruptedIOException()
                n <= FilmCore.REFUSED -> throw FilmRefusedException(FilmCore.REFUSED - n)
                else -> throw FilmLostException(silent = n == FilmCore.SILENT)
            }
        }
    }

    private fun tell(film: Long) = log("the film: ${core.tale(film)}")

    fun length(film: Long): Long = core.length(film)

    /** The address the link has led to, and the content type. */
    fun about(film: Long): Pair<String, String> = core.about(film).let { it.substringBefore('\n') to it.substringAfter('\n') }

    /** The player plays, and the film is [secs] long. */
    @Synchronized fun plays(secs: Double) {
        if (film == 0L || !hidden && secs == this.secs) return
        hidden = false
        // (When it was asked for, the film before it may still have had its memory.)
        if (this.secs == 0.0 && !shrunk) allow(maxOf(limit, room()))
        this.secs = secs
        core.lasts(film, secs)
        setRoom()
    }

    @Synchronized fun holds(secs: Double): Boolean = film == 0L || core.holds(film, secs)

    @Synchronized fun pace(): Double = if (film == 0L) 0.0 else core.pace(film)

    /** Memory is short: from now on half as much. */
    @Synchronized fun shrink() {
        if (film == 0L) return
        // (It was given back too soon.)
        if (grew) calmMs = minOf(calmMs * 2, LONGEST_CALM_MS)
        grew = false
        shrunk = true
        shortAt = clock()
        change(maxOf(limit / 2, LITTLE))
    }

    /** Memory was short, and has not been for a while: it comes back little by little, as long as there is some to spare. */
    @Synchronized private fun grow() {
        if (film == 0L || !shrunk || hidden || clock() - shortAt < calmMs) return
        val spare = room()
        // (It is never told less than that.)
        if (spare <= LITTLE) return
        grew = true
        change(minOf(full, limit + limit / 4, limit + spare / 2))
        shrunk = limit < full
    }

    private fun change(to: Long) {
        if (to == limit) return
        log("the film may keep ${to / MIB} MB instead of ${limit / MIB}")
        limit = to
        setRoom()
    }

    /** Nobody sees the player: until it plays again it keeps little. */
    @Synchronized fun hide() {
        hidden = true
        setRoom()
    }

    private fun setRoom() {
        if (film == 0L) return
        val (ahead, behind) = parts(if (hidden) minOf(limit, LITTLE) else limit)
        core.room(film, ahead, behind)
    }

    /** The player has stopped. [forGood]: it will not open anything any more. */
    @Synchronized fun close(forGood: Boolean = false) {
        over = over || forGood
        if (isRead && film != 0L) tell(film)
        isRead = false
        isWarm = false
        if (film != 0L) core.close(film)
        film = 0
    }

    @Synchronized private fun leave(film: Long) {
        // (Closed meanwhile: that says nothing about the server.)
        if (film != this.film) throw InterruptedIOException()
        leaves = true
        close()
    }

    /** The player gives up a read by interrupting its thread. */
    private fun checkInterrupted() {
        if (Thread.interrupted()) throw InterruptedIOException()
    }

    private fun parts(room: Long) = filmRoom(room, if (secs > 0) core.length(film) else 0, secs)

    private companion object {
        const val WAIT_MS = 25
        const val LOOK_MS = 5_000

        /** So long after it was opened the log says how it goes. */
        val TOLD_MS = longArrayOf(10_000, 60_000)
        const val MIB = 1024 * 1024L
        const val LITTLE = 32 * MIB
        const val CALM_MS = 30_000L
        const val LONGEST_CALM_MS = 5 * 60_000L
    }
}
