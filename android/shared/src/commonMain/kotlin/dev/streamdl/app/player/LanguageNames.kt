package dev.streamdl.app.player

/**
 * An addon's or a file's language as people tell them apart: "pt-br" is another one than "pt", and the two ways to
 * write Chinese are two. Else its 2-letter code ([languageCode] knows only those). What is not known stays as it is.
 */
fun languageTag(lang: String): String {
    val text = lang.trim().lowercase()
    val words = text.split(' ', '-', '_', '(', ')', '[', ']', ',', '.', '/').filter { it.isNotEmpty() }
    val first = words.firstOrNull() ?: return ""
    (OWN_CODES[text] ?: BY_NATIVE_NAME[text])?.let { return it }
    val base = CODES[first] ?: languageOfName(text) ?: words.firstNotNullOfOrNull { BY_NAME[it] ?: BY_NATIVE_NAME[it] } ?: return text
    return VARIANTS.firstOrNull { it.of == base && words.any(it.words::contains) }?.tag ?: base
}

/** The language in words: "Portuguese, Brazil". Null: it is not said. */
fun languageName(lang: String): String? {
    val tag = languageTag(lang)
    if (tag in NOTHING) return null
    return VARIANTS.firstOrNull { it.tag == tag }?.name ?: NAME_OF[tag] ?: lang.trim().replaceFirstChar { it.titlecase() }
}

/** The language as those who speak it call it: "Română". Its English name where that is not known here; null: it is not said. */
fun nativeLanguageName(lang: String): String? = NATIVE[languageTag(lang)] ?: languageName(lang)

/** All that subtitles can be asked for in, by their own names. */
val subtitleLanguages: List<String> by lazy { NATIVE_NAMES.split('|').map { it.substringBefore(' ') }.sortedBy { alphabetical(NATIVE.getValue(it)) } }

/** For an order in which "Čeština" stands before "Dansk". */
internal fun alphabetical(name: String): String = name.lowercase().replace('č', 'c').replace('í', 'i')

/** Whether [lang], in an addon's words, is [wanted] or another kind of it ("pob" for "pt"). */
fun isLanguage(lang: String, wanted: String): Boolean =
    languageTag(lang).substringBefore('-').let { it.isNotEmpty() && it == languageTag(wanted).substringBefore('-') }

private class Variant(val tag: String, val name: String, val words: Set<String>) {
    val of = tag.substringBefore('-')
}

private val VARIANTS = listOf(
    Variant("pt-br", "Portuguese, Brazil", setOf("br", "brazil", "brasil", "brazilian", "brasileiro")),
    Variant("zh-hans", "Chinese, simplified", setOf("hans", "cn", "sg", "simplified", "chs", "简体", "简体中文")),
    Variant("zh-hant", "Chinese, traditional", setOf("hant", "tw", "hk", "mo", "traditional", "cht", "繁體", "繁體中文")),
    Variant("es-419", "Spanish, Latin America", setOf("419", "la", "mx", "latin", "latam", "latino", "latinoamérica")),
    Variant("fr-ca", "French, Canada", setOf("ca", "canada", "canadian", "québec")),
)

/** Codes that only subtitle addons use. */
private val OWN_CODES = mapOf(
    "pob" to "pt-br", "pb" to "pt-br", "brazilian" to "pt-br", "zht" to "zh-hant", "cht" to "zh-hant", "zhs" to "zh-hans", "chs" to "zh-hans", "zhc" to "zh-hans",
    "zhe" to "zh", "ze" to "zh", "ea" to "es-419", "spl" to "es-419", "spn" to "es", "scc" to "sr", "scr" to "hr", "nob" to "no", "nb" to "no", "iw" to "he", "in" to "id", "cn" to "zh-hans",
)

private val NOTHING = setOf("", "und", "mis", "mul", "zxx", "unknown")

/** Each language: its 2-letter code, its 3-letter ones, its name. */
private const val LANGUAGES =
    "af afr Afrikaans|am amh Amharic|an arg Aragonese|ar ara Arabic|as asm Assamese|ast ast Asturian|az aze Azerbaijani|be bel Belarusian|bg bul Bulgarian|bn ben Bengali|bo bod,tib Tibetan|" +
        "br bre Breton|bs bos Bosnian|ca cat Catalan|cs ces,cze Czech|cy cym,wel Welsh|da dan Danish|de deu,ger German|dz dzo Dzongkha|el ell,gre Greek|en eng English|eo epo Esperanto|" +
        "es spa Spanish|et est Estonian|eu eus,baq Basque|fa fas,per Persian|fi fin Finnish|fil fil Filipino|fo fao Faroese|fr fra,fre French|fy fry Frisian|ga gle Irish|gd gla Scottish Gaelic|" +
        "gl glg Galician|gu guj Gujarati|ha hau Hausa|he heb Hebrew|hi hin Hindi|hr hrv Croatian|ht hat Haitian Creole|hu hun Hungarian|hy hye,arm Armenian|ia ina Interlingua|id ind Indonesian|" +
        "ig ibo Igbo|is isl,ice Icelandic|it ita Italian|ja jpn Japanese|jv jav Javanese|ka kat,geo Georgian|kk kaz Kazakh|kl kal Greenlandic|km khm Khmer|kn kan Kannada|ko kor Korean|" +
        "ku kur Kurdish|ky kir Kyrgyz|la lat Latin|lb ltz Luxembourgish|lo lao Lao|lt lit Lithuanian|lv lav Latvian|me mne Montenegrin|mg mlg Malagasy|mi mri,mao Maori|mk mkd,mac Macedonian|" +
        "ml mal Malayalam|mn mon Mongolian|mni mni Manipuri|mr mar Marathi|ms msa,may Malay|mt mlt Maltese|my mya,bur Burmese|ne nep Nepali|nl nld,dut Dutch|nn nno Norwegian Nynorsk|" +
        "no nor Norwegian|nv nav Navajo|oc oci Occitan|or ori Odia|pa pan Punjabi|pl pol Polish|ps pus Pashto|pt por Portuguese|qu que Quechua|rm roh Romansh|ro ron,rum Romanian|" +
        "ru rus Russian|rw kin Kinyarwanda|sa san Sanskrit|sat sat Santali|sd snd Sindhi|se sme Northern Sami|si sin Sinhala|sk slk,slo Slovak|sl slv Slovenian|sm smo Samoan|so som Somali|" +
        "sq sqi,alb Albanian|sr srp Serbian|su sun Sundanese|sv swe Swedish|sw swa Swahili|syr syr Syriac|ta tam Tamil|te tel Telugu|tg tgk Tajik|th tha Thai|ti tir Tigrinya|tk tuk Turkmen|" +
        "tl tgl Tagalog|tr tur Turkish|tt tat Tatar|ug uig Uyghur|uk ukr Ukrainian|ur urd Urdu|uz uzb Uzbek|vi vie Vietnamese|wo wol Wolof|xh xho Xhosa|yi yid Yiddish|yo yor Yoruba|" +
        "yue yue Cantonese|zh zho,chi Chinese|zu zul Zulu"

private val ALL by lazy { LANGUAGES.split('|').map { it.split(' ', limit = 3) } }
private val NAME_OF by lazy { ALL.associate { (code, _, name) -> code to name } }
private val CODES by lazy { ALL.flatMap { (code, long, _) -> (long.split(',') + code).map { it to code } }.toMap() }
private val BY_NAME by lazy { ALL.associate { (code, _, name) -> name.lowercase() to code } }

/** The languages films have subtitles in, by their own names. */
private const val NATIVE_NAMES =
    "af Afrikaans|ar العربية|az Azərbaycanca|be Беларуская|bg Български|bn বাংলা|bs Bosanski|ca Català|cs Čeština|cy Cymraeg|da Dansk|de Deutsch|el Ελληνικά|en English|eo Esperanto|" +
        "es Español|es-419 Español (Latinoamérica)|et Eesti|eu Euskara|fa فارسی|fi Suomi|fil Filipino|fr Français|fr-ca Français (Canada)|ga Gaeilge|gl Galego|gu ગુજરાતી|he עברית|hi हिन्दी|hr Hrvatski|" +
        "hu Magyar|hy Հայերեն|id Bahasa Indonesia|is Íslenska|it Italiano|ja 日本語|ka ქართული|kk Қазақша|km ខ្មែរ|kn ಕನ್ನಡ|ko 한국어|ku Kurdî|lo ລາວ|lt Lietuvių|lv Latviešu|me Crnogorski|mk Македонски|" +
        "ml മലയാളം|mn Монгол|mr मराठी|ms Bahasa Melayu|my မြန်မာ|ne नेपाली|nl Nederlands|no Norsk|pa ਪੰਜਾਬੀ|pl Polski|pt Português|pt-br Português (Brasil)|ro Română|ru Русский|si සිංහල|sk Slovenčina|" +
        "sl Slovenščina|so Soomaali|sq Shqip|sr Српски|sv Svenska|sw Kiswahili|ta தமிழ்|te తెలుగు|th ไทย|tl Tagalog|tr Türkçe|uk Українська|ur اردو|uz Oʻzbekcha|vi Tiếng Việt|zh-hans 简体中文|zh-hant 繁體中文"

private val BY_NATIVE_NAME by lazy { NATIVE.entries.associate { (code, name) -> name.lowercase() to code } }

private val NATIVE by lazy { NATIVE_NAMES.split('|').associate { it.substringBefore(' ') to it.substringAfter(' ') } + ("zh" to "中文") }
