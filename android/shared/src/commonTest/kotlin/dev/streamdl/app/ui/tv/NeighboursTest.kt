package dev.streamdl.app.ui.tv

import kotlin.test.Test
import kotlin.test.assertEquals

class NeighboursTest {
    private fun title(id: Char) = Front("$id", "movie", "Title $id")
    private fun row(ids: String) = ids.map(::title)
    private fun order(near: String, on: Char, from: Char?) = inTravel(row(near), title(on), from?.let(::title)).joinToString("") { it.id }

    @Test
    fun the_ones_the_remote_is_going_to_come_first() {
        assertEquals("dea", order("abcde", on = 'c', from = 'b'))
        assertEquals("bae", order("abcde", on = 'c', from = 'd'))
        // The row may leave out the title itself.
        assertEquals("dea", order("abde", on = 'c', from = 'b'))
        assertEquals("bae", order("abde", on = 'c', from = 'd'))
    }

    @Test
    fun from_another_row_the_nearest_on_both_sides() {
        assertEquals("deba", order("abcde", on = 'c', from = 'x'))
        assertEquals("deba", order("abcde", on = 'c', from = null))
    }

    @Test
    fun at_the_ends_of_a_row() {
        assertEquals("bc", order("abc", on = 'a', from = null))
        assertEquals("c", order("abc", on = 'a', from = 'b'))
        assertEquals("a", order("abc", on = 'c', from = 'b'))
        assertEquals("", order("", on = 'a', from = 'b'))
    }

    @Test
    fun a_title_without_neighbours_does_not_keep_those_of_the_last() {
        val light = Spotlight()
        light.light(title('a')) { row("abc") }
        assertEquals("abc", light.near().joinToString("") { it.id })
        light.wanted = title('x')
        assertEquals(emptyList(), light.near())
        assertEquals("a", light.from?.id)
        // The same title again: it was not left.
        light.light(title('x')) { row("xy") }
        assertEquals("a", light.from?.id)
    }
}
