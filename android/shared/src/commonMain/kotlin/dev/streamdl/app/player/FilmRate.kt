package dev.streamdl.app.player

import kotlin.math.abs
import kotlin.math.roundToInt

// A film has 24 pictures a second and a television shows 60: every other picture stands longer than the one before it, and
// slow movements stutter. A television can also show 24, or 50 for the films and channels of Europe. Which rate a film has,
// and which one the screen is to have for it. Plain Kotlin, tested on the host.

/** A way the screen can work: its size, how often a second it is drawn, and the kinds of HDR it can show then. */
data class ScreenMode(val id: Int, val width: Int, val height: Int, val hz: Float, val hdr: Set<Int> = emptySet()) {
    /** The same but for its number: the system can number all of them anew when the screen changes. */
    fun isLike(other: ScreenMode) = width == other.width && height == other.height && abs(hz - other.hz) < 0.01f

    /** Each picture of a film of [fps] stands as long as the next (but for one in many seconds). */
    fun suits(fps: Float) = errorFor(fps) < MOST_ERROR

    /** How far it is from a whole number of times [fps]. */
    internal fun errorFor(fps: Float): Float {
        val times = (hz / fps).roundToInt().coerceAtLeast(1)
        return abs(hz / (times * fps) - 1)
    }
}

/**
 * The mode of [all] that the screen, now in [now], is to go to for a film of [fps]; null: it stays. Only one of the same size
 * that shows all the HDR it shows now. Of several the fastest: the player's own controls move with it.
 */
fun screenFor(fps: Float, now: ScreenMode, all: List<ScreenMode>): ScreenMode? {
    if (now.suits(fps)) return null
    val suiting = all.filter { it.width == now.width && it.height == now.height && it.hdr.containsAll(now.hdr) && it.suits(fps) }
    val least = suiting.minOfOrNull { it.errorFor(fps) } ?: return null
    // (50.000004 is 50.)
    return suiting.filter { it.errorFor(fps) < least + SAME_ERROR }.maxByOrNull { it.hz }
}

/** The rate that films have and [fps] means; null: none, and the screen is left alone. */
fun knownRate(fps: Double): Float? = RATES.minBy { abs(fps / it - 1) }.takeIf { abs(fps / it - 1) < SAME_RATE }?.toFloat()

/**
 * The rate of a video whose pictures are shown at [timesUs], in any order: the pictures of a film lie in the file as they are
 * decoded. Null: too few, some are missing, or it has no steady rate.
 */
fun filmRate(timesUs: LongArray): Float? {
    // (Both halves of an interlaced picture can have the same time.) Between the last ones some are still to come.
    val times = timesUs.sorted().distinct().dropLast(REORDERED)
    val n = times.size
    if (n < FEWEST) return null
    // The line through all of them: the times of a Matroska file are rounded to milliseconds, and that is as much as 24 and 23.976 differ in two seconds.
    val middle = (n - 1) / 2.0
    val mean = times.sumOf { (it - times[0]).toDouble() } / n
    var above = 0.0
    var below = 0.0
    times.forEachIndexed { i, time ->
        above += (i - middle) * (time - times[0] - mean)
        below += (i - middle) * (i - middle)
    }
    val stepUs = above / below
    if (times.indices.any { i -> abs(times[i] - times[0] - mean - (i - middle) * stepUs) > stepUs / 4 }) return null
    val rate = knownRate(1e6 / stepUs) ?: return null
    // With few of them the one that nearly every film has.
    return if (n >= ENOUGH) rate else knownRate(rate.roundToInt() * NTSC) ?: rate
}

/** Finds the rate of a video that does not name it, in the times of its pictures as they come. */
class RateFinder {
    private val times = LongArray(PICTURES)
    private var count = 0
    private var tries = 0

    /** The time of the next picture. Says the rate once, when it is known. */
    fun add(timeUs: Long): Float? {
        if (tries == TRIES) return null
        times[count++] = timeUs
        if (count < PICTURES) return null
        count = 0
        tries++
        return filmRate(times)?.also { tries = TRIES }
    }

    /** The next pictures are from another place. */
    fun jumped() {
        count = 0
    }

    private companion object {
        const val PICTURES = 60

        /** After so many times [PICTURES] it has no steady rate. */
        const val TRIES = 5
    }
}

private const val NTSC = 1000 / 1001.0
private val RATES = doubleArrayOf(24 * NTSC, 24.0, 25.0, 30 * NTSC, 30.0, 50.0, 60 * NTSC, 60.0).toList()

/** 24 on 23.976 is let through: one picture in 42 seconds. 60 for 59.94 as well: one in 17, as the television does it all the time. */
private const val MOST_ERROR = 0.002f
private const val SAME_ERROR = 0.0003f
private const val SAME_RATE = 0.003

/** So many pictures can lie in the file before one that is shown earlier. */
private const val REORDERED = 8
private const val FEWEST = 24

/** Enough pictures to tell 24 from 23.976. */
private const val ENOUGH = 48
