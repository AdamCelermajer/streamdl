package dev.streamdl.app.player

import dev.streamdl.app.platform.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A television that does what a test says, and its clock. */
private class FakeScreen : RateScreen {
    override var modes = listOf(23.976f, 24f, 25f, 50f, 60f).mapIndexed { i, hz -> ScreenMode(i + 1, 3840, 2160, hz) }
    override var now: ScreenMode? = modes.last()
    override var clockMs = 0L
    val asked = ArrayList<Int>()
    private val waiting = ArrayList<Pair<Long, Runnable>>()
    private var changed: (() -> Unit)? = null
    val isFollowed get() = changed != null

    override fun ask(id: Int) {
        if ((asked.lastOrNull() ?: 0) != id) asked += id
    }

    override fun follow(changed: (() -> Unit)?) {
        this.changed = changed
    }

    override fun later(ms: Long, what: Runnable) {
        waiting += clockMs + ms to what
    }

    override fun never(what: Runnable) {
        waiting.removeAll { it.second === what }
    }

    override fun log(text: String) = Unit

    fun goesTo(hz: Float) {
        now = modes.first { it.hz == hz }
        changed?.invoke()
    }

    fun numbersAnew() {
        modes = modes.map { it.copy(id = it.id + 100) }
        now = modes.first { it.hz == now?.hz }
        changed?.invoke()
    }

    fun passes(ms: Long) {
        val end = clockMs + ms
        while (true) {
            val next = waiting.filter { it.first <= end }.minByOrNull { it.first } ?: break
            waiting -= next
            clockMs = maxOf(clockMs, next.first)
            next.second.run()
        }
        clockMs = end
    }
}

private class FakeStore : KeyValueStore {
    val all = HashMap<String, Any?>()
    override fun getString(key: String) = all[key] as String?
    override fun putString(key: String, value: String?) { all[key] = value }
    override fun getBoolean(key: String, default: Boolean) = all[key] as Boolean? ?: default
    override fun putBoolean(key: String, value: Boolean) { all[key] = value }
}

class ScreenRateTest {
    private val screen = FakeScreen()
    private val prefs = PlayerPrefs(FakeStore()).apply { matchRate = true }
    private val said = ArrayList<Boolean>()
    private lateinit var rate: ScreenRate
    private fun start() = ScreenRate(screen, prefs) { said += rate.holds }.also { rate = it }

    @Test
    fun `the film waits until the screen has its rate`() {
        start().begins("tt1", isFilm = true)
        assertFalse(rate.holds)
        rate.found(23.976f)
        // At once, before the main thread has looked.
        assertTrue(rate.holds)
        screen.passes(0)
        assertEquals(listOf(1), screen.asked)
        screen.passes(700)
        screen.goesTo(23.976f)
        screen.passes(999)
        assertTrue(rate.holds)
        screen.passes(1)
        assertFalse(rate.holds)
        assertEquals(listOf(true, false), said)
        // It stays there, whatever else is told.
        screen.goesTo(23.976f)
        rate.found(23.976f)
        screen.passes(5_000)
        assertFalse(rate.holds)
        assertEquals(listOf(1), screen.asked)
    }

    @Test
    fun `the next time the screen is asked before the film is opened`() {
        start().begins("tt1", isFilm = true)
        rate.found(23.976f)
        screen.passes(0)
        rate.close()
        assertEquals(listOf(1, 0), screen.asked)
        assertFalse(rate.holds)
        assertFalse(screen.isFollowed)

        start().begins("tt1", isFilm = true)
        assertEquals(listOf(1, 0, 1), screen.asked)
        assertTrue(rate.holds)
        screen.goesTo(23.976f)
        rate.found(23.976025f)
        screen.passes(1_000)
        assertFalse(rate.holds)

        // From another source it is another film.
        rate.found(25f)
        assertTrue(rate.holds)
        screen.passes(0)
        assertEquals(4, screen.asked.last())
        assertEquals(25f, prefs.rateOf("tt1"))
    }

    @Test
    fun `a screen that does not come is not waited for`() {
        start().begins(null, isFilm = true)
        rate.found(24f)
        screen.passes(3_499)
        assertTrue(rate.holds)
        screen.passes(1)
        assertFalse(rate.holds)
        // It comes after all: the film plays on.
        screen.goesTo(24f)
        assertFalse(rate.holds)
        screen.passes(5_000)
        assertEquals(listOf(true, false), said)
    }

    @Test
    fun `a screen that comes and goes is waited for, but not for ever`() {
        start().begins(null, isFilm = true)
        rate.found(24f)
        screen.passes(500)
        screen.goesTo(24f)
        screen.passes(500)
        screen.goesTo(60f)
        screen.passes(900)
        assertTrue(rate.holds)
        screen.goesTo(24f)
        screen.passes(999)
        assertTrue(rate.holds)
        screen.passes(1)
        assertFalse(rate.holds)

        rate.found(50f)
        screen.passes(3_000)
        screen.goesTo(50f)
        screen.passes(499)
        assertTrue(rate.holds)
        screen.passes(1)
        assertFalse(rate.holds)
    }

    @Test
    fun `the modes get other numbers`() {
        start().begins(null, isFilm = true)
        rate.found(24f)
        screen.passes(0)
        screen.numbersAnew()
        assertEquals(listOf(2, 102), screen.asked)
        screen.goesTo(24f)
        screen.passes(1_000)
        assertFalse(rate.holds)
        screen.numbersAnew()
        assertEquals(202, screen.asked.last())
        assertFalse(rate.holds)
        // Another television, which has nothing for it.
        screen.modes = listOf(ScreenMode(1, 1920, 1080, 60f))
        screen.goesTo(60f)
        assertEquals(0, screen.asked.last())
        assertFalse(rate.holds)
    }

    @Test
    fun `where nobody sees the film the screen is as always`() {
        start().begins("tt1", isFilm = true)
        rate.found(25f)
        screen.passes(0)
        rate.shows(true)
        rate.shows(false)
        assertEquals(listOf(4, 0), screen.asked)
        assertFalse(rate.holds)
        screen.goesTo(60f)
        rate.found(25f)
        screen.passes(5_000)
        assertEquals(listOf(4, 0), screen.asked)
        // Back again.
        rate.shows(true)
        assertEquals(listOf(4, 0, 4), screen.asked)
        assertTrue(rate.holds)
    }

    @Test
    fun `the screen of the player before this one is kept`() {
        screen.now = screen.modes.first()
        prefs.keepRate("tt1", 23.976025f)
        start().begins("tt1", isFilm = true)
        assertEquals(listOf(1), screen.asked)
        assertFalse(rate.holds)
        // The next one is another kind of film; and one that nothing is known of.
        prefs.keepRate("tt2", 50f)
        rate.begins("tt2", isFilm = true)
        assertEquals(listOf(1, 4), screen.asked)
        assertTrue(rate.holds)
        rate.begins("tt3", isFilm = true)
        assertEquals(listOf(1, 4, 0), screen.asked)
        assertFalse(rate.holds)
    }

    @Test
    fun `a rate that the screen loses is waited for again`() {
        // The player before this one has just closed: the screen is about to go back to 60, and comes again.
        screen.now = screen.modes.first()
        prefs.keepRate("tt1", 23.976025f)
        start().begins("tt1", isFilm = true)
        assertFalse(rate.holds)
        screen.goesTo(60f)
        assertTrue(rate.holds)
        screen.goesTo(23.976f)
        screen.passes(1_000)
        assertFalse(rate.holds)
        assertEquals(listOf(true, false), said)
        // Lost for good: not waited for longer than any other.
        screen.goesTo(60f)
        screen.passes(3_500)
        screen.goesTo(60f)
        assertFalse(rate.holds)
        assertEquals(listOf(1), screen.asked)
    }

    @Test
    fun `what is even already changes nothing`() {
        start().begins("tt1", isFilm = true)
        rate.found(30f)
        screen.passes(5_000)
        rate.found(29.97f)
        screen.passes(0)
        assertEquals(listOf(5), screen.asked)
        assertFalse(true in said)
        // No screen has this.
        rate.found(12f)
        screen.passes(0)
        assertEquals(listOf(5), screen.asked)
        assertFalse(rate.holds)
    }

    @Test
    fun `who has waited for nothing hears that, too`() {
        start().begins(null, isFilm = true)
        // The screen has this already, but the player looks before the main thread does, and stops.
        for (fps in listOf(30f, 29.97f)) {
            said.clear()
            rate.found(fps)
            assertTrue(rate.holds)
            screen.passes(0)
            assertFalse(rate.holds)
            assertEquals(listOf(false), said)
        }
        // Once is enough.
        rate.found(29.97f)
        screen.passes(5_000)
        assertEquals(listOf(false), said)
    }

    @Test
    fun `the shown pictures say it where the file does not`() {
        prefs.keepRate("channel", 23.976025f)
        start().begins("channel", isFilm = false)
        assertEquals(listOf(1), screen.asked)
        for (i in 0 until 60) rate.picture(i * 20_000L)
        screen.passes(0)
        assertEquals(listOf(1, 4), screen.asked)
        assertEquals(50f, prefs.rateOf("channel"))
        // Known now: they are not looked at any more.
        for (i in 0 until 60) rate.picture(i * 40_000L)
        for (i in 0 until 60) rate.picture(i * 41_667L)
        screen.passes(0)
        assertEquals(listOf(1, 4), screen.asked)
    }

    @Test
    fun `nothing is done while the setting is off, nor on a telephone`() {
        prefs.matchRate = false
        prefs.keepRate("tt1", 24f)
        start().begins("tt1", isFilm = true)
        rate.found(25f)
        for (i in 0 until 60) rate.picture(i * 40_000L)
        rate.shows(false)
        rate.shows(true)
        screen.passes(5_000)
        rate.close()
        assertTrue(screen.asked.isEmpty() && said.isEmpty() && !rate.holds && !screen.isFollowed)
        assertEquals(24f, prefs.rateOf("tt1"))

        prefs.matchRate = true
        ScreenRate(null, prefs) { said += true }.apply {
            begins("tt1", isFilm = true)
            found(25f)
            picture(0)
            shows(false)
            close()
            assertFalse(holds)
        }
        assertTrue(said.isEmpty())
    }

    @Test
    fun `the newest two hundred titles are remembered`() {
        for (i in 0 until 200) prefs.keepRate("title $i", 24f)
        prefs.keepRate("title 0", 25f)
        prefs.keepRate("new one", 23.976025f)
        assertEquals(25f, prefs.rateOf("title 0"))
        assertEquals(23.976025f, prefs.rateOf("new one"))
        assertEquals(null, prefs.rateOf("title 1"))
        assertEquals(24f, prefs.rateOf("title 2"))
        prefs.keepRate("two\nlines", 24f)
        assertEquals(null, prefs.rateOf("two"))
        assertEquals(24f, prefs.rateOf("title 2"))
    }
}
