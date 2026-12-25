package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleLanguagesTest {
    @Test
    fun addonsWriteLanguagesInManyWays() {
        for (lang in listOf("en", "eng", "ENG", "en-US", "en_GB", "English", "English (SDH)", "english [cc]")) assertEquals("en", languageCode(lang), lang)
        assertEquals("pt", languageCode("pt-br"))
        assertEquals("es", languageCode("Español"))
        assertEquals("xx", languageCode("xx"))
        assertEquals("", languageCode(" "))
    }

    @Test
    fun aCodeIsNoName() {
        assertNull(languageOfName("pt-br"))
        assertNull(languageOfName("und"))
        assertEquals("fr", languageOfName("Track 2 - [French]"))
    }
}
