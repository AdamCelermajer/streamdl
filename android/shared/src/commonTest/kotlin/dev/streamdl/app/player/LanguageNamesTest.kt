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
    fun aLanguageInItsOwnWords() {
        assertEquals(listOf("Română", "Română", "Português (Brasil)", "English", "Klingon", null), listOf("rum", "ro", "pob", "en-US", "klingon", "und").map(::nativeLanguageName))
        // Each one that can be asked for is known by its code, and has an English name to be found by.
        for (code in subtitleLanguages) assertEquals(code, languageTag(code))
        assertEquals(emptyList(), subtitleLanguages.filter { languageName(it).equals(it, ignoreCase = true) })
    }

    @Test
    fun addonsWriteThemInTheirOwnWords() {
        for (lang in listOf("ro", "ron", "rum", "Romanian", "ro-RO", "Română", "română (forced)", "ROMÂNĂ")) assertEquals("ro", languageTag(lang), lang)
        assertEquals(listOf("pt-br", "pt-br", "es-419", "cs", "id", "vi", "zh-hans"), listOf("Português (Brasil)", "Português do Brasil", "Español (Latinoamérica)", "Čeština", "Bahasa Indonesia", "Tiếng Việt", "简体中文").map(::languageTag))
        for (code in subtitleLanguages) assertEquals(code, languageTag(nativeLanguageName(code)!!))
    }

    @Test
    fun theVariantsBelongToTheirLanguage() {
        assertEquals("pt-br", languageTag("pob"))
        assertEquals("zh-hant", languageTag("zht"))
        assertEquals("ca", languageTag("ca"))
        assertEquals("la", languageTag("lat"))
    }
}
