package dev.streamdl.app.ui.settings

import dev.streamdl.app.player.nativeLanguageName
import dev.streamdl.app.player.subtitleLanguages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SubtitleLanguagesTest {
    @Test
    fun whatIsLikelyStandsFirst() {
        assertEquals(listOf("ro", "de", "en"), languagesFor(listOf("ro"), "de-AT").take(3))
        assertEquals(listOf("en", "af"), languagesFor(listOf("en"), "en-US").take(2))
        val all = languagesFor(emptyList(), "ro")
        assertEquals(subtitleLanguages.toSet(), all.toSet())
        assertEquals(all.distinct(), all)
        assertTrue(all.size > 70 && all.all { nativeLanguageName(it) != null })
    }

    @Test
    fun aLanguageIsFoundByAnyOfItsNames() {
        fun found(words: String) = subtitleLanguages.filter { isFound(it, words) }
        assertEquals(listOf("ro"), found("Rom"))
        assertEquals(listOf("ro"), found("română"))
        assertTrue("ro" in found("ro"))
        assertEquals(listOf("pt", "pt-br"), found("Portu").sorted())
        assertEquals(subtitleLanguages, found(" "))
        assertTrue(found("klingon").isEmpty())
    }

    @Test
    fun theRowNamesTheFirstTwo() {
        assertEquals("Off", languagesLabel(emptyList()))
        assertEquals("Română", languagesLabel(listOf("ro")))
        assertEquals("Română, English +2", languagesLabel(listOf("ro", "en", "fr", "de")))
    }
}
