package dev.streamdl.app.ui.tv

import kotlin.test.Test
import kotlin.test.assertEquals

class TitleRowTest {
    private fun around(row: String, at: Int) = row.toList().around(at).joinToString("")

    @Test
    fun a_title_and_the_two_on_each_side_of_it() {
        assertEquals("bcdef", around("abcdefg", 3))
        assertEquals("abc", around("abcdefg", 0))
        assertEquals("abcd", around("abcdefg", 1))
        assertEquals("efg", around("abcdefg", 6))
        assertEquals("a", around("a", 0))
        // The row has become shorter in the meantime.
        assertEquals("", around("ab", 5))
        assertEquals("", around("", 0))
    }
}
