package dev.streamdl.app.ui.tv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PrintedTest {
    private fun name(raw: String) = channelName(raw).let { it.name to it.quality }

    @Test
    fun aChannelsNameIsWhatPeopleSay() {
        assertEquals("BBC One" to "HD", name("UK: BBC One FHD [backup]"))
        assertEquals("Kan 11" to "HD", name("IL | Kan 11 HD"))
        assertEquals("Discovery" to "4K", name("Discovery 4K (50fps)"))
        assertEquals("ערוץ 12" to "HD", name("ערוץ 12 HD"))
        assertEquals("Meridian News" to null, name("Meridian News"))
        assertEquals("CNN" to null, name("CNN"))
        assertEquals("NBC Sports" to null, name("US - NBC Sports"))
        // Nothing would be left of it.
        assertEquals("HD" to "HD", name("HD"))
    }

    @Test
    fun itsLettersAreItsNumberOrItsInitials() {
        assertEquals("5", channelLetters("Channel 5"))
        assertEquals("S5", channelLetters("Sport 5"))
        assertEquals("BBC", channelLetters("BBC One"))
        assertEquals("BC", channelLetters("Blue Coast"))
        assertEquals("K", channelLetters("Kitchen"))
        assertEquals("12", channelLetters("ערוץ 12"))
        assertTrue(channelLetters("").length <= 1)
    }

    @Test
    fun aPrintedNameHasFourLinesAtMost() {
        assertEquals(listOf("DUNE:", "PART", "THREE"), printedLines("Dune: Part Three"))
        assertEquals(listOf("THE LAST", "MAN ON", "EARTH"), printedLines("The Last Man on Earth"))
        assertTrue(printedLines("One flew over the high and very lonely cuckoo's nest again").size <= 4)
        assertEquals(emptyList(), printedLines(" "))
    }

    @Test
    fun theSameNameAlwaysHasTheSameColour() {
        assertSame(inkOf("Dune"), inkOf("Dune"))
        assertNotEquals(1, listOf("Dune", "Elf", "From", "Friends", "Arena Sport", "Vinyl").map { inkOf(it) }.distinct().size)
    }

    @Test
    fun aRowThatPassedIsGoneAndTheNextIsDim() {
        assertEquals(1f, rowAlpha(0f))
        assertEquals(0f, rowAlpha(-60f))
        assertEquals(0.5f, rowAlpha(205f))
    }

    @Test
    fun aDescriptionEndsWithASentenceOrAWord() {
        val text = "Paul Atreides unites with the Fremen. He seeks revenge against the conspirators who destroyed his family."
        assertEquals("Paul Atreides unites with the Fremen.", cutAt(text, 50))
        assertEquals("Paul Atreides unites with the Fremen. He seeks revenge against the…", cutAt(text, 72))
        assertEquals(text, cutAt(text, text.length))
    }
}
