package dev.streamdl.app.player

import kotlin.math.roundToLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilmRateTest {
    private val film = 23.976025f
    private val rates = listOf(23.976025f, 24f, 25f, 29.97003f, 30f, 50f, 59.94006f, 60.000004f)

    /** What a 4K television lists: each rate in 4K and in 1080p. */
    private val modes = listOf(3840 to 2160, 1920 to 1080).flatMap { (w, h) -> rates.map { w to h to it } }
        .mapIndexed { i, (size, hz) -> ScreenMode(330 + i, size.first, size.second, hz, setOf(2, 3)) }
    private val usual = modes.first { it.width == 3840 && it.hz > 59.99f }

    private fun goes(fps: Float, now: ScreenMode = usual, all: List<ScreenMode> = modes) = screenFor(fps, now, all)?.hz

    /** The times of [n] pictures of a film of [fps] that begins at [fromUs], as a file with steps of [roundUs] has them. */
    private fun times(fps: Double, n: Int = 60, fromUs: Long = 0, roundUs: Long = 1_000) =
        LongArray(n) { ((fromUs + it * 1e6 / fps) / roundUs).roundToLong() * roundUs }

    private fun near(fps: Double, found: Float?) = assertEquals(fps, assertNotNull(found).toDouble(), 0.001)

    @Test
    fun theScreenGoesToTheRateOfTheFilm() {
        assertEquals(23.976025f, goes(film))
        assertEquals(24f, goes(24f))
        assertEquals(50f, goes(25f))
        assertEquals(50f, goes(50f))
        // What is even at 60 already, but for a picture in 17 seconds.
        for (fps in listOf(29.97003f, 30f, 59.94006f, 60f)) assertNull(goes(fps), "$fps")
    }

    @Test
    fun itKeepsItsSize() {
        assertEquals(3840, screenFor(film, usual, modes)?.width)
        assertEquals(1920, screenFor(film, modes.last(), modes)?.width)
        assertNull(goes(film, all = modes.filter { it.width == 1920 || it == usual }))
    }

    @Test
    fun itKeepsItsHdr() {
        val poorer = modes.map { if (it.hz < 24f) it.copy(hdr = setOf(2)) else it }
        assertEquals(24f, goes(film, all = poorer))
        assertNull(goes(film, all = modes.map { if (it == usual) it else it.copy(hdr = emptySet()) }))
        // More of it is no harm.
        assertEquals(23.976025f, goes(film, now = usual.copy(hdr = emptySet())))
    }

    @Test
    fun withoutItsOwnRateTheNearestWillDo() {
        assertEquals(24f, goes(film, all = modes.filter { it.hz >= 24f }))
        assertNull(goes(film, all = modes.filter { it.hz > 24f }))
        assertEquals(25f, goes(25f, all = modes.filter { it.hz != 50f }))
        assertEquals(119.88012f, goes(film, all = modes + usual.copy(id = 1, hz = 119.88012f)))
        assertNull(goes(film, all = listOf(usual)))
        assertNull(goes(film, all = emptyList()))
    }

    @Test
    fun ratesThatAreAllButTheSameAreTheSame() {
        // (Some televisions say 50.000004.)
        assertEquals(50.000004f, goes(25f, all = modes.map { if (it.hz == 50f) it.copy(hz = 50.000004f) else it }))
    }

    @Test
    fun theNextFilmIsJudgedByWhereTheScreenIsThen() {
        val at24 = modes.first { it.width == 3840 && it.hz < 24f }
        assertNull(goes(24f, now = at24))
        assertEquals(50f, goes(25f, now = at24))
        assertEquals(60.000004f, goes(30f, now = at24))
        assertEquals(59.94006f, goes(29.97003f, now = at24))
        assertTrue(at24.suits(film) && !at24.suits(50f) && !usual.suits(film))
        // Another number for the same mode.
        assertTrue(at24.isLike(at24.copy(id = 7)) && !at24.isLike(modes.first { it.hz == 24f }) && !at24.isLike(at24.copy(width = 1920)))
    }

    @Test
    fun theRateIsInTheTimesOfThePictures() {
        for (fps in listOf(24000 / 1001.0, 24.0, 25.0, 30000 / 1001.0, 30.0, 50.0)) {
            // Wherever it begins between two milliseconds.
            for (from in 0L until 1_000_000L step 7_919) near(fps, filmRate(times(fps, fromUs = from)))
        }
        // As a transport stream has them.
        for (fps in listOf(24000 / 1001.0, 24.0, 25.0, 50.0, 60000 / 1001.0, 60.0)) near(fps, filmRate(times(fps, fromUs = 1_234_567, roundUs = 11)))
    }

    @Test
    fun picturesComeAsTheyAreDecoded() {
        val film = times(24000 / 1001.0, 68)
        // The last of each four first, as with B-frames.
        val mixed = film.toList().chunked(4).flatMap { listOf(it.last()) + it.dropLast(1) }
        near(23.976, filmRate(mixed.take(60).toLongArray()))
        near(23.976, filmRate(film.take(60).shuffled(Random(3)).toLongArray()))
    }

    @Test
    fun halvesOfAPictureCountAsOne() {
        near(25.0, filmRate(times(25.0, 32).flatMap { listOf(it, it) }.toLongArray()))
    }

    @Test
    fun fewPicturesAreJudgedWithCare() {
        assertNull(filmRate(LongArray(0)))
        assertNull(filmRate(times(25.0, 31)))
        near(25.0, filmRate(times(25.0, 32)))
        // 24 cannot be told from what nearly every film has.
        near(23.976, filmRate(times(24.0, 55)))
        near(24.0, filmRate(times(24.0, 56)))
        near(59.94, filmRate(times(60.0, 40)))
        near(50.0, filmRate(times(50.0, 40)))
    }

    @Test
    fun whatIsNotSteadyHasNoRate() {
        val film = times(24.0, 61).toList()
        // One picture is missing, wherever: the rate of what is left would be a wrong one.
        for (gone in 1..50) assertNull(filmRate(film.filterIndexed { i, _ -> i != gone }.toLongArray()), "$gone")
        // A jump in the middle, a telephone's video, one of another rate.
        assertNull(filmRate((film.take(30) + film.drop(30).map { it + 60_000_000 }).toLongArray()))
        val random = Random(5)
        assertNull(filmRate(film.map { it + random.nextLong(-15_000, 15_000) }.toLongArray()))
        assertNull(filmRate(times(15.0)))
        assertNull(filmRate(LongArray(60) { 5 }))
        // The pictures of a DVD stand for two and three fields in turn: still 24 of them a second.
        near(23.976, filmRate(LongArray(60) { (it * 1001 / 24.0 * 1000 + if (it % 2 == 0) 0 else 8_342).roundToLong() }))
    }

    @Test
    fun theNamedRateIsOneThatFilmsHave() {
        near(23.976, knownRate(1e9 / 41_708_333))
        near(24.0, knownRate(1e9 / 41_666_666))
        near(23.976, knownRate(23.98))
        near(25.0, knownRate(25.05))
        for (fps in listOf(0.0, 1.0, 15.0, 24.5, 48.0, 90_000.0, Double.POSITIVE_INFINITY, Double.NaN)) assertNull(knownRate(fps), "$fps")
    }

    @Test
    fun theRateIsFoundAsThePicturesCome() {
        val finder = RateFinder()
        val found = times(25.0, 200).map { finder.add(it) }
        // Once, and as soon as it can be known.
        assertEquals(listOf(59), found.indices.filter { found[it] != null })

        // The first pictures are from the beginning, the others from where it was left.
        val resumed = RateFinder()
        times(25.0, 30).forEach { assertNull(resumed.add(it)) }
        resumed.jumped()
        assertEquals(25f, times(25.0, 60, fromUs = 900_000_000).toList().firstNotNullOfOrNull { resumed.add(it) })

        // Not said by who jumped: the next sixty tell.
        val jumps = RateFinder()
        times(25.0, 30).forEach { assertNull(jumps.add(it)) }
        assertEquals(25f, times(25.0, 90, fromUs = 900_000_000).toList().firstNotNullOfOrNull { jumps.add(it) })

        // One without a steady rate is given up.
        val phone = RateFinder()
        times(17.0, 300).forEach { assertNull(phone.add(it)) }
        times(25.0, 200).forEach { assertNull(phone.add(it)) }
    }
}
