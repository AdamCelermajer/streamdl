package dev.streamdl.app.ui.common

import coil3.request.Disposable
import coil3.request.ImageResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlin.test.Test
import kotlin.test.assertEquals

class RowAheadTest {
    private val asked = mutableListOf<Int>()
    private val dropped = mutableListOf<Int>()

    private inner class Asked(private val at: Int) : Disposable {
        override val job: Deferred<ImageResult> = CompletableDeferred()
        override val isDisposed: Boolean get() = at in dropped
        override fun dispose() {
            dropped += at
        }
    }

    private fun row(count: Int, there: Set<Int> = emptySet()) = AheadOfRow(count) { at ->
        if (at in there) null else Asked(at).also { asked += at }
    }

    @Test
    fun the_places_the_row_is_going_to() {
        assertEquals(listOf(10, 11, 12, 13, 14), nextIn(50, 0..7, 1..8))
        // Only one end of what is seen has moved.
        assertEquals(listOf(10, 11, 12, 13, 14), nextIn(50, 0..7, 0..8))
        assertEquals(listOf(9, 10, 11, 12, 13), nextIn(50, 0..7, 1..7))
        assertEquals(listOf(18, 17, 16, 15, 14), nextIn(50, 21..28, 20..27))
        assertEquals(listOf(18, 17, 16, 15, 14), nextIn(50, 20..28, 20..27))
    }

    @Test
    fun not_past_the_ends_of_the_row() {
        assertEquals(listOf(10, 11), nextIn(12, 0..7, 1..8))
        assertEquals(emptyList(), nextIn(12, 3..10, 4..11))
        assertEquals(listOf(1, 0), nextIn(12, 4..11, 3..10))
        assertEquals(emptyList(), nextIn(12, 1..8, 0..7))
    }

    @Test
    fun a_row_that_is_only_looked_at_asks_for_nothing() {
        val row = row(50)
        row.sees(IntRange.EMPTY)
        row.sees(0..7)
        row.sees(0..7)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun under_a_held_key_each_is_asked_for_once_and_before_it_is_seen() {
        val row = row(40, there = setOf(12))
        for (first in 0..32) {
            row.sees(first..first + 7)
            if (first > 0) for (at in 10..minOf(first + 8, 39)) assertEquals(at != 12, at in asked, "$at, seen from $first")
        }
        assertEquals((10..39).filter { it != 12 }, asked)
    }

    @Test
    fun a_row_that_turns_drops_what_it_has_not_come_to() {
        val row = row(50)
        row.sees(10..17)
        row.sees(11..18)
        assertEquals(listOf(20, 21, 22, 23, 24), asked)
        assertEquals(emptyList(), dropped)
        asked.clear()
        row.sees(10..17)
        assertEquals(listOf(20, 21, 22, 23, 24), dropped)
        assertEquals(listOf(8, 7, 6, 5, 4), asked)
        // And back again: what was dropped is asked for anew.
        asked.clear()
        row.sees(11..18)
        assertEquals(listOf(20, 21, 22, 23, 24), asked)
    }

    @Test
    fun nothing_is_left_when_the_row_is_gone() {
        val row = row(50)
        row.sees(0..7)
        row.sees(1..8)
        row.dropAll()
        assertEquals(asked, dropped)
    }
}
