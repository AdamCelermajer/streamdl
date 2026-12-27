package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LanguageNamesTest {
    private fun named(name: String?, vararg codes: String) = codes.forEach { assertEquals(name, languageName(it), it) }

    @Test
    fun codesHaveNames() {
        named("English", "en", "eng", "en-US", "en_GB", "English (SDH)")
        named("Croatian", "hr", "hrv", "scr")
        named("Icelandic", "ice", "isl", "Icelandic")
        named("Norwegian", "no", "nor", "nb", "nob")
        named("Hebrew", "he", "iw", "heb")
    }

    @Test
    fun theVariantsPeopleTellApart() {
        named("Portuguese", "pt", "por", "pt-PT")
        named("Portuguese, Brazil", "pt-BR", "pt_br", "pob", "pb", "Portuguese (Brazil)", "Brazilian Portuguese", "Brazilian")
        named("Chinese", "zh", "chi", "zho", "ze", "zhe")
        named("Chinese, simplified", "zh-CN", "zhs", "chs", "zh-Hans", "Chinese (Simplified)")
        named("Chinese, traditional", "zht", "zh-TW", "cht", "zh-Hant-HK", "Chinese (Traditional)")
        named("Spanish, Latin America", "es-419", "es-MX", "spl", "Spanish (Latin America)")
        named("Spanish", "spa", "es-ES")
        named("French, Canada", "fr-CA")
    }

    @Test
    fun whatIsNotKnownStaysAndNothingHasNoName() {
        named("Klingon", "klingon", "Klingon")
        for (none in listOf("", " ", "und", "mul")) assertNull(languageName(none), none)
    }

    @Test
    fun theVariantsBelongToTheirLanguage() {
        assertEquals("pt-br", languageTag("pob"))
        assertEquals("zh-hant", languageTag("zht"))
        assertEquals("ca", languageTag("ca"))
        assertEquals("la", languageTag("lat"))
    }
}
