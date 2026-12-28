package dev.streamdl.app.player

import dev.streamdl.app.bridge.Playing
import kotlin.test.Test
import kotlin.test.assertEquals

class FilmFirstTest {
    private var now = 1_000_000L
    private val said = ArrayList<Playing>()
    private fun film(always: Boolean = false) = FilmFirst(always, { now }, { said += it })

    /** [seconds] looks, one a second. */
    private fun FilmFirst.looks(seconds: Int, plays: Boolean = true, waits: Boolean = false, reserveMs: Long = 0, loads: Boolean = false) = repeat(seconds) {
        now += 1_000
        look(plays, waits, reserveMs, loads)
    }

    @Test
    fun aFilmOnAFastLineLeavesTheDownloadsAlone() {
        film().apply {
            looks(5, waits = true) // it opens
            for (reserve in 5..50 step 5) looks(1, reserveMs = reserve * 1_000L, loads = true)
            looks(20, reserveMs = 48_000, loads = true)
            // A jump: the reserve is built up anew.
            looks(4, waits = true, reserveMs = 0, loads = true)
            for (reserve in 1..15) looks(1, reserveMs = reserve * 1_000L, loads = true)
            // Its end: nothing is left to load.
            looks(10, reserveMs = 2_000)
            end()
        }
        assertEquals(listOf(Playing.FILM, Playing.NOTHING), said)
    }

    @Test
    fun aShrinkingReserveNeedsAllUntilTheEnd() {
        film().apply {
            looks(5, reserveMs = 48_000, loads = true)
            for (reserve in 47 downTo 15) looks(1, reserveMs = reserve * 1_000L, loads = true)
            assertEquals(listOf(Playing.FILM), said)
            looks(3, reserveMs = 14_000, loads = true)
            assertEquals(Playing.NEEDS_ALL, said.last())
            looks(30, reserveMs = 48_000, loads = true)
            end()
            begin()
            looks(1)
        }
        assertEquals(listOf(Playing.FILM, Playing.NEEDS_ALL, Playing.NOTHING, Playing.FILM), said)
    }

    @Test
    fun oneThatRunsEmptyNeedsAllUntilItIsPausedForLong() {
        film().apply {
            looks(10)
            looks(2, waits = true)
            looks(5)
            assertEquals(listOf(Playing.FILM), said)
            looks(4, waits = true)
            looks(29, plays = false)
            looks(1)
            assertEquals(listOf(Playing.FILM, Playing.NEEDS_ALL), said)
            looks(31, plays = false)
            assertEquals(Playing.NOTHING, said.last())
            looks(5)
        }
        assertEquals(listOf(Playing.FILM, Playing.NEEDS_ALL, Playing.NOTHING, Playing.FILM), said)
    }

    @Test
    fun oneThatDoesNotStartNeedsAllLater() {
        film().apply {
            looks(10, waits = true)
            assertEquals(listOf(Playing.FILM), said)
            looks(1, waits = true)
        }
        assertEquals(Playing.NEEDS_ALL, said.last())
    }

    @Test
    fun aTvGivesAllFromTheStart() {
        film(always = true).apply {
            looks(5)
            looks(31, plays = false)
            looks(1)
            end()
        }
        assertEquals(listOf(Playing.NEEDS_ALL, Playing.NOTHING, Playing.NEEDS_ALL, Playing.NOTHING), said)
    }
}
