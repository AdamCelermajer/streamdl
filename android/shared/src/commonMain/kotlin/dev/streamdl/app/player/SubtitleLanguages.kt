package dev.streamdl.app.player

/** An addon's language ("eng", "pol", "pt-br", "English") as a 2-letter code where it is known. */
fun languageCode(lang: String): String {
    val l = lang.trim().lowercase()
    return ISO3[l] ?: languageOfName(l) ?: l.substringBefore('-').substringBefore('_')
}

/** The language that is named in a text ("English (SDH)", "Subs [Español]"); null: none that is known here. */
fun languageOfName(name: String): String? {
    val words = name.lowercase().split(' ', '[', ']', '-', '_', '(', ')', ',', '.', '/', '|', ':').filter { it.isNotBlank() }
    return words.firstNotNullOfOrNull { NAMES[it] ?: ISO3[it] }
}

private val ISO3 = mapOf(
    "eng" to "en", "spa" to "es", "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de", "ita" to "it",
    "por" to "pt", "pob" to "pt", "pol" to "pl", "rus" to "ru", "dut" to "nl", "nld" to "nl", "swe" to "sv",
    "nor" to "no", "dan" to "da", "fin" to "fi", "tur" to "tr", "ara" to "ar", "heb" to "he", "chi" to "zh",
    "zho" to "zh", "jpn" to "ja", "kor" to "ko", "gre" to "el", "ell" to "el", "hun" to "hu", "cze" to "cs",
    "ces" to "cs", "rum" to "ro", "ron" to "ro", "ukr" to "uk", "hin" to "hi", "vie" to "vi", "ind" to "id",
)

private val NAMES = mapOf(
    "english" to "en", "spanish" to "es", "español" to "es", "french" to "fr", "français" to "fr", "german" to "de", "deutsch" to "de",
    "italian" to "it", "italiano" to "it", "portuguese" to "pt", "português" to "pt", "polish" to "pl", "polski" to "pl",
    "russian" to "ru", "русский" to "ru", "dutch" to "nl", "nederlands" to "nl", "swedish" to "sv", "norwegian" to "no",
    "danish" to "da", "finnish" to "fi", "turkish" to "tr", "türkçe" to "tr", "arabic" to "ar", "العربية" to "ar", "hebrew" to "he",
    "עברית" to "he", "chinese" to "zh", "中文" to "zh", "japanese" to "ja", "日本語" to "ja", "korean" to "ko", "한국어" to "ko",
    "greek" to "el", "hungarian" to "hu", "czech" to "cs", "romanian" to "ro", "ukrainian" to "uk", "hindi" to "hi",
    "vietnamese" to "vi", "indonesian" to "id", "persian" to "fa", "farsi" to "fa", "croatian" to "hr", "serbian" to "sr",
    "bulgarian" to "bg", "slovak" to "sk", "slovenian" to "sl", "thai" to "th", "malay" to "ms", "catalan" to "ca",
    "estonian" to "et", "latvian" to "lv", "lithuanian" to "lt",
)
