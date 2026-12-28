package dev.streamdl.app.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultAllocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

private const val MIB = 1024L * 1024

/** A core whose server says what a test wants. */
internal open class FakeFilmCore(var answers: List<Int> = listOf(FilmCore.FILM), val bytes: ByteArray = ByteArray(1000) { it.toByte() }) : FilmCore {
    val opened = CopyOnWriteArrayList<String>()
    val closed = CopyOnWriteArrayList<Long>()
    val rooms = ArrayList<Long>()
    val lengths = ArrayList<Double>()
    var size: Long? = null

    /** What a read finds before the bytes. */
    val reads = ArrayDeque<Int>()
    private var asked = 0

    override fun open(url: ByteArray, headers: ByteArray, ahead: Long, behind: Long): Long {
        opened += String(url) + "\n" + String(headers)
        rooms += ahead + behind
        asked = 0
        return opened.size.toLong()
    }

    override fun answer(film: Long, ms: Int) = if (film in closed) FilmCore.CLOSED else answers[minOf(asked++, answers.size - 1)]
    override fun length(film: Long) = size ?: bytes.size.toLong()
    override fun about(film: Long) = "http://there/film.mkv\nvideo/x-matroska"

    override fun read(film: Long, at: Long, into: ByteArray, offset: Int, max: Int, ms: Int): Int {
        if (film in closed) return FilmCore.CLOSED
        reads.removeFirstOrNull()?.let { return it }
        val n = minOf(max, 100, bytes.size - at.toInt())
        if (n == 0) return FilmCore.END
        bytes.copyInto(into, offset, at.toInt(), at.toInt() + n)
        return n
    }

    override fun lasts(film: Long, secs: Double) { lengths += secs }
    override fun holds(film: Long, secs: Double) = false
    var pace = 0.0
    override fun pace(film: Long) = pace
    override fun tale(film: Long) = "film $film"
    override fun room(film: Long, ahead: Long, behind: Long) { rooms += ahead + behind }
    override fun close(film: Long) { closed += film }
}

/** A video of an hour, in one piece. */
private object Hour : Timeline() {
    override fun getWindowCount() = 1
    override fun getPeriodCount() = 1
    override fun getIndexOfPeriod(uid: Any) = 0
    override fun getUidOfPeriod(periodIndex: Int): Any = this
    @Suppress("DEPRECATION")
    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period = period.set(this, this, 0, 3_600_000_000, 0)
    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window = window.apply { mediaItem = MediaItem.EMPTY }
}

class FilmReaderTest {
    private fun reader(core: FilmCore, isMemoryLow: () -> Boolean = { false }, clock: () -> Long = { 0 }) =
        FilmReader("http://here/film", listOf("Referer" to "http://a/", "Cookie" to "b"), core, isMemoryLow, clock) { 200 * MIB }

    @Test
    fun `the log says how it goes when it is opened, twice later, and at its end`() {
        val said = ArrayList<String>()
        var now = 1_000L
        val reader = FilmReader("http://here/film", emptyList(), FakeFilmCore(bytes = ByteArray(100_000)), clock = { now }, log = { said += it }) { 200 * MIB }
        reader.warm()
        now += 700
        reader.ask()
        assertEquals(listOf("the film was asked for 700 ms ahead"), said)
        reader.open()
        reader.open()
        assertEquals("the film: film 1", said.drop(1).single())
        repeat(30) {
            now += 6_000
            reader.read(1, it * 10L, ByteArray(10), 0, 10)
        }
        assertEquals(4, said.size)
        reader.close(forGood = true)
        reader.close(forGood = true)
        assertEquals(5, said.size)
        assertTrue(said.none { "here" in it })
    }

    @Test
    fun `it is asked for once, before it is opened`() {
        val core = FakeFilmCore(listOf(FilmCore.WAITS, FilmCore.WAITS, FilmCore.FILM))
        val reader = reader(core)
        reader.ask()
        assertFalse(reader.isRead)
        assertEquals(1L, reader.open())
        assertEquals(1L, reader.open())
        assertTrue(reader.isRead)
        assertEquals(listOf("http://here/film\nReferer: http://a/\nCookie: b\n"), core.opened)
        assertEquals("http://there/film.mkv" to "video/x-matroska", reader.about(1))
    }

    @Test
    fun `what the core cannot read is left to the usual way for good`() {
        for (answer in listOf(FilmCore.NOT_FOR_THIS, FilmCore.LOST, FilmCore.REFUSED - 404)) {
            val core = FakeFilmCore(listOf(answer))
            val reader = reader(core)
            assertEquals(0L, reader.open())
            assertEquals(0L, reader.open())
            assertFalse(reader.isRead)
            assertEquals(1, core.opened.size)
            assertEquals(listOf(1L), core.closed)
        }
    }

    @Test
    fun `a server that was waited for is not waited for again at once`() {
        val reader = reader(FakeFilmCore(listOf(FilmCore.SILENT)))
        assertTrue(assertThrows(FilmLostException::class.java) { reader.open() }.silent)
        assertEquals(0L, reader.open())
    }

    @Test
    fun `errors of a read are told apart, and it goes on after them`() {
        val core = FakeFilmCore()
        val reader = reader(core)
        val film = reader.open()
        val into = ByteArray(300)
        core.reads += listOf(FilmCore.WAITS, FilmCore.LOST, FilmCore.SILENT, FilmCore.REFUSED - 403)
        assertFalse(assertThrows(FilmLostException::class.java) { reader.read(film, 5, into, 0, 300) }.silent)
        assertTrue(assertThrows(FilmLostException::class.java) { reader.read(film, 5, into, 0, 300) }.silent)
        assertEquals(403, assertThrows(FilmRefusedException::class.java) { reader.read(film, 5, into, 0, 300) }.status)
        assertEquals(100, reader.read(film, 5, into, 7, 293))
        assertEquals(core.bytes[5], into[7])
        assertEquals(FilmCore.END, reader.read(film, 1000, into, 0, 300))
    }

    @Test
    fun `a read that waits ends when its thread is interrupted, and when the film is closed`() {
        val waits = object : FakeFilmCore() {
            override fun read(film: Long, at: Long, into: ByteArray, offset: Int, max: Int, ms: Int): Int {
                if (film in closed) return FilmCore.CLOSED
                val end = System.nanoTime() + ms * 1_000_000L
                while (System.nanoTime() < end) Thread.onSpinWait()
                return FilmCore.WAITS
            }
        }
        for (end in listOf<(Thread, FilmReader) -> Unit>({ t, _ -> t.interrupt() }, { _, r -> r.close() })) {
            val reader = reader(waits)
            val film = reader.open()
            var ended: Throwable? = null
            val reads = thread { ended = runCatching { reader.read(film, 0, ByteArray(10), 0, 10) }.exceptionOrNull() }
            Thread.sleep(60)
            end(reads, reader)
            reads.join(1000)
            assertTrue("$ended", ended is InterruptedIOException)
        }
    }

    @Test
    fun `memory is given back when it is short, when nobody looks, and at the end`() {
        val core = FakeFilmCore()
        core.size = 60_000 * MIB
        var low = false
        var now = 0L
        val reader = reader(core, { low }, { now })
        val film = reader.open()
        assertEquals(200 * MIB, core.rooms.last())
        low = true
        now = 6_000
        reader.read(film, 0, ByteArray(10), 0, 10)
        assertEquals(100 * MIB, core.rooms.last())
        reader.hide()
        assertEquals(32 * MIB, core.rooms.last())
        reader.plays(5400.0)
        reader.plays(5400.0)
        assertEquals(100 * MIB, core.rooms.last())
        assertEquals(4, core.rooms.size)
        assertEquals(listOf(5400.0), core.lengths)
        reader.close()
        // Opened again it is asked for again, with no more than before.
        assertEquals(2L, reader.open())
        assertEquals(100 * MIB, core.rooms.last())
        repeat(5) { reader.shrink() }
        assertEquals(32 * MIB, core.rooms.last())
        reader.close(forGood = true)
        assertThrows(InterruptedIOException::class.java) { reader.open() }
        assertEquals(listOf(1L, 2L), core.closed)
    }

    @Test
    fun `memory comes back when it was not short for a while`() {
        val core = FakeFilmCore()
        core.size = 60_000 * MIB
        var low = false
        var now = 0L
        var free = 200 * MIB
        val said = ArrayList<String>()
        val reader = FilmReader("http://here/film", emptyList(), core, { low }, { now }, { said += it }) { free }
        val film = reader.open()
        fun looks(atMs: Long, isLow: Boolean = false): Long {
            now = atMs
            low = isLow
            reader.read(film, 0, ByteArray(10), 0, 10)
            return core.rooms.last() / MIB
        }
        assertEquals(200, looks(10_000))
        assertEquals(100, looks(20_000, isLow = true))
        assertEquals(50, looks(26_000, isLow = true))
        // For 30 s after the last time nothing changes.
        assertEquals(50, looks(55_000))
        assertEquals(62, looks(61_000))
        // No more than half of what is free now, and nothing where that is little.
        free = 34 * MIB
        assertEquals(78, looks(67_000))
        free = 32 * MIB
        assertEquals(78, looks(73_000))
        free = 200 * MIB
        // Short again: that was too soon, and it takes twice as long.
        assertEquals(39, looks(79_000, isLow = true))
        assertEquals(39, looks(138_000))
        assertEquals(48, looks(144_000))
        // Nobody sees the player.
        reader.hide()
        assertEquals(32, looks(150_000))
        reader.plays(5400.0)
        assertEquals(48, core.rooms.last() / MIB)
        // Never more than it had, and then it is as if nothing had been.
        for (i in 1..20) looks(150_000 + i * 6_000L)
        assertEquals(200 * MIB, core.rooms.last())
        val rooms = core.rooms.size
        looks(400_000)
        assertEquals(rooms, core.rooms.size)
        assertEquals("the film may keep 100 MB instead of 200", said.first { "may keep" in it })
        assertTrue("$said", said.none { "here" in it })
    }

    @Test
    fun `a film that comes fast starts with less, but only one that was seen to`() {
        val core = FakeFilmCore()
        val reader = reader(core)
        var held = false
        val loads = FilmLoadControl(64 * MIB.toInt(), 0, reader, memory = null, held = { held })
        val id = PlayerId("")
        loads.onPrepared(id)
        fun starts(aheadMs: Long, rebuffering: Boolean = false, speed: Float = 1f) = loads.shouldStartPlayback(
            LoadControl.Parameters(id, Hour, MediaSource.MediaPeriodId(Hour), 0, aheadMs * 1000, speed, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET),
        )
        core.pace = 5.0
        // The usual way reads it: nobody measures there.
        assertFalse(starts(400))
        reader.open()
        assertTrue(starts(300))
        assertFalse(starts(299))
        assertFalse(starts(300, speed = 1.5f))
        assertTrue(starts(600, speed = 2f))
        core.pace = 2.5
        assertTrue(starts(300))
        assertFalse(starts(600, speed = 2f))
        for (pace in listOf(0.0, 1.9)) {
            core.pace = pace
            assertFalse(starts(999))
            assertTrue(starts(1000))
        }
        // It ran out all the same.
        core.pace = 5.0
        assertFalse(starts(3_900, rebuffering = true))
        assertTrue(starts(4_000, rebuffering = true))
        // The screen is dark.
        held = true
        assertFalse(starts(50_000))
    }

    @Test
    fun `a film that stands still gets more room, or its sound may never start`() {
        val reader = reader(FakeFilmCore())
        reader.open()
        var held = false
        var now = 0L
        val loads = FilmLoadControl(64 * MIB.toInt(), 0, reader, memory = null, pool = DefaultAllocator(true, MIB.toInt()), held = { held }, clock = { now })
        val id = PlayerId("")
        loads.onPrepared(id)
        // The small part is full from the start: only what is said here lets it go on.
        val pool = loads.getAllocator(id)
        repeat(20) { pool.allocate() }
        fun loads(atMs: Long, plays: Boolean = true) = loads.shouldContinueLoading(
            LoadControl.Parameters(id, Hour, MediaSource.MediaPeriodId(Hour), atMs * 1000, 1_600_000, 1f, plays, false, C.TIME_UNSET, C.TIME_UNSET),
        )
        assertFalse(loads(0))
        now = 699
        assertFalse(loads(0))
        now = 700
        assertTrue(loads(0))
        // It moves.
        assertFalse(loads(40))
        // It is paused, or waits for the screen.
        now = 5_000
        assertFalse(loads(40, plays = false))
        held = true
        now = 9_000
        assertFalse(loads(40))
        held = false
        now = 9_699
        assertFalse(loads(40))
        now = 9_700
        assertTrue(loads(40))
        // Not more than the whole buffer.
        repeat(44) { pool.allocate() }
        assertFalse(loads(40))
    }

    @Test
    fun `a film that is closed while it is opened goes no other way`() {
        val core = object : FakeFilmCore(listOf(FilmCore.WAITS)) {
            override fun answer(film: Long, ms: Int): Int = if (film in closed) FilmCore.CLOSED else FilmCore.WAITS
        }
        val reader = reader(core)
        var ended: Throwable? = null
        val opens = thread { ended = runCatching { reader.open() }.exceptionOrNull() }
        while (core.opened.isEmpty()) Thread.sleep(1)
        reader.close()
        opens.join(5000)
        assertTrue("$ended", ended is InterruptedIOException)
        core.answers = listOf(FilmCore.FILM)
        assertFalse(reader.isRead)
    }

    @Test
    fun `a film that is asked for ahead takes little until it is played`() {
        val core = FakeFilmCore()
        val reader = reader(core)
        reader.warm()
        reader.warm()
        assertEquals(listOf(32 * MIB), core.rooms)
        reader.ask()
        assertEquals(1L, reader.open())
        assertEquals(listOf(32 * MIB, 200 * MIB), core.rooms)
        assertEquals(1, core.opened.size)
        assertTrue(core.closed.isEmpty())
        // The player was faster.
        val late = reader(FakeFilmCore().also { core.rooms.clear() })
        late.ask()
        late.warm()
        assertEquals(1L, late.open())
    }

    @Test
    fun `what went wrong ahead of time is tried anew`() {
        for (answer in listOf(FilmCore.LOST, FilmCore.SILENT, FilmCore.REFUSED - 503, FilmCore.NOT_FOR_THIS)) {
            val core = FakeFilmCore(listOf(answer))
            val reader = reader(core)
            reader.warm()
            reader.ask()
            assertEquals(listOf(1L), core.closed)
            assertEquals(listOf(32 * MIB, 200 * MIB), core.rooms)
            core.answers = listOf(FilmCore.FILM)
            assertEquals(2L, reader.open())
        }
    }

    @Test
    fun `one film waits, for the player that plays it, and not for long`() {
        val core = FakeFilmCore()
        val place = WarmPlace()
        val link = FilmLink("http://here/film", listOf("Referer" to "http://a/"))
        val other = FilmLink("http://here/film", listOf("Referer" to "http://b/"))
        var left = 0
        fun put(link: FilmLink, keepMs: Long = 60_000) = reader(core).also { place.put(link, keepMs, { synchronized(core) { left++ } }) { it } }
        fun soon(what: () -> Boolean) {
            repeat(200) { if (synchronized(core) { what() }) return else Thread.sleep(10) }
            throw AssertionError("it did not come to that")
        }

        val film = put(link)
        // (It is there already.)
        put(link)
        soon { core.opened.size == 1 && left == 1 }
        assertEquals("FilmLink", "$link")
        assertSame(film, place.take(link))
        assertNull(place.take(link))
        soon { left == 2 }
        assertTrue(core.closed.isEmpty())

        // Another headers, another film; and it goes, too.
        put(link)
        soon { core.opened.size == 2 }
        assertNull(place.take(other))
        soon { core.closed == listOf(2L) }

        put(link)
        soon { core.opened.size == 3 }
        put(other)
        soon { core.opened.size == 4 && core.closed == listOf(2L, 3L) }
        place.empty()
        soon { core.closed == listOf(2L, 3L, 4L) }

        put(link, keepMs = 30)
        soon { core.closed.size == 4 }
        assertNull(place.take(link))
        soon { left == 6 }
    }

    @Test
    fun `the film before this one had its memory still`() {
        val core = FakeFilmCore()
        core.size = 60_000 * MIB
        var free = 100 * MIB
        val reader = FilmReader("http://here/film", emptyList(), core) { free }
        reader.ask()
        assertEquals(100 * MIB, core.rooms.last())
        free = 200 * MIB
        reader.plays(5400.0)
        assertEquals(200 * MIB, core.rooms.last())
        free = 300 * MIB
        reader.plays(5400.0)
        assertEquals(200 * MIB, core.rooms.last())
    }
}
