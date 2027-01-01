package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.player.languageTag
import dev.streamdl.app.ui.common.formatBytes

// The choice behind the download button of an episode or a movie: which of the addons' streams
// is the best one within the user's limits. Plain Kotlin, tested on the host (SmartPickTest).
//
// Addons describe a stream in free text ("Examplio\n1080p", "Some.Show.S01E02.1080p.WEB-DL...",
// "👤 120 💾 4.1 GB"): everything here is read from that, and what is not said counts as unknown.

/** What is asked of the stream to download. */
data class SmartWish(
    /** The show's or movie's name: its own words ("The Italian Job", "Cam") say nothing about the file. */
    val title: String,
    val movie: Boolean,
    /** The largest file allowed. Null: any size. */
    val limitBytes: Long?,
    /** 720, 1080 or 2160: never more lines than this. */
    val maxHeight: Int,
    /** The length of the video, if known: a file far too small for its resolution looks worse than a lower one. */
    val minutes: Int? = null,
    /** Languages (2-letter codes) the user understands: a dub in another one is the last choice. */
    val languages: Set<String> = setOf("en"),
    /** Prefer files that bring subtitles in one of these languages: inside, or sent by the addon. (Those of the subtitle addons go with any file.) */
    val subtitles: List<String> = listOf("en"),
    /** `StreamItem.bingeGroup` of what was downloaded of this show before: more of the same is preferred. */
    val worked: String? = null,
    /** A torrent only when no link is acceptable: it is downloaded only while the app is on screen ([dev.streamdl.app.platform.AppPlatform.torrentsNeedApp]). */
    val linksFirst: Boolean = false,
    /** Only the downloader enforces a byte limit as the HLS segments arrive. */
    val enforceHlsLimit: Boolean = false,
)

/** The best of [streams] for [wish], or null when none is acceptable. The first of equals wins (the addons' own order). */
fun pickStream(streams: List<StreamItem>, wish: SmartWish): StreamItem? = pickStreams(streams, wish).firstOrNull()

/**
 * The best of [streams] for [wish], then what to try when it turns out to be of no use: the next
 * best ones, but none that is much worse. For a link only links: a torrent is asked about first.
 */
fun pickStreams(streams: List<StreamItem>, wish: SmartWish): List<StreamItem> {
    val ranked = streams.mapNotNull { stream ->
        val facts = factsOf(stream, wish.title)
        if (!isAcceptable(stream, facts, wish)) return@mapNotNull null
        val people = if (needsPeople(stream)) peoplePoints(facts.seeders) else 0
        val worked = if (wish.worked != null && stream.bingeGroup == wish.worked) WORKED_POINTS else 0
        stream to score(facts, wish) + people + worked
    }.sortedByDescending { it.second }.let { all -> if (wish.linksFirst) all.filterNot { needsPeople(it.first) }.ifEmpty { all } else all }
    val (best, bestScore) = ranked.firstOrNull() ?: return emptyList()
    return ranked
        .filter { (stream, score) -> score >= bestScore - MUCH_WORSE && (needsPeople(best) || !needsPeople(stream)) }
        .take(1 + OTHERS).map { it.first }
}

/** It says that it is larger than 4K. */
internal fun isLargerThan4K(stream: StreamItem, title: String): Boolean = (factsOf(stream, title).height ?: 0) > 2160

/**
 * What is watched in the place of an 8K file where the device cannot decode one: the best of [streams] up to 4K, of any size. To make
 * the 8K picture smaller it would have to be decoded first. Null: there is no other one.
 */
fun upTo4K(streams: List<StreamItem>, video: MetaSnapshot): StreamItem? {
    // (A stream that is only watched need not be one that can be saved.)
    val usable = streams.filter { it.playable }.associateBy { it.copy(downloadable = true) }
    return usable[pickStream(usable.keys.toList(), SmartPrefs().wishFor(video, runtime = null).copy(limitBytes = null, maxHeight = 2160))]
}

/** True if [stream] may be downloaded for [wish] at all. */
fun isAcceptable(stream: StreamItem, wish: SmartWish): Boolean = isAcceptable(stream, factsOf(stream, wish.title), wish)

/**
 * Why [pickStream] found nothing, for the user. Null: there are no streams at all (the streams
 * sheet says that itself). [noTorrents]: why torrents cannot be used (`TorrentGate.whyNot`).
 */
fun whyNothingFits(streams: List<StreamItem>, wish: SmartWish, noTorrents: String? = null): String? {
    if (streams.isEmpty()) return null
    val usable = streams.filter { it.downloadable }
    if (usable.isEmpty()) {
        return if (noTorrents != null && streams.any { it.source is StreamSource.Torrent }) "$noTorrents."
        else "None of these streams can be downloaded."
    }
    val limit = wish.limitBytes
    if (limit != null && usable.none { s -> fitsSize(s, factsOf(s, wish.title), wish) }) {
        return "No stream under ${(limit + GB / 2) / GB}\u00A0GB. Pick one yourself."
    }
    if (usable.any { needsPeople(it) && isAcceptable(it, factsOf(it, wish.title), wish, evenAlone = true) }) {
        return "No stream with seeders fits your settings. Pick one yourself."
    }
    return "No stream fits your settings. Pick one yourself."
}

/** "1080p · 3.2 GB": what was picked, for the message. Empty when nothing of it is known. */
fun describePick(stream: StreamItem, title: String): String {
    val facts = factsOf(stream, title)
    return listOfNotNull(
        facts.height?.let { if (it == 2160) "4K" else "${it}p" },
        facts.sizeBytes?.let(::formatBytes),
    ).joinToString(" · ")
}

/** Minutes of a title's runtime as addons write it: "45 min", "1h 52min", "112". */
fun runtimeMinutes(runtime: String?): Int? {
    val text = runtime?.lowercase() ?: return null
    val hours = HOURS.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val minutes = (MINUTES.find(text)?.groupValues?.get(1) ?: text.trim().takeIf { t -> t.all { it in '0'..'9' } })?.toIntOrNull() ?: 0
    return (hours * 60 + minutes).takeIf { it in 1..1000 }
}

private val HOURS = Regex("(\\d+)\\s*h")
private val MINUTES = Regex("(\\d+)\\s*m")

// ------------------------------------------------------------------------------------------
// The choice
// ------------------------------------------------------------------------------------------

/** [evenAlone]: also a torrent that nobody shares. */
private fun isAcceptable(stream: StreamItem, facts: StreamFacts, wish: SmartWish, evenAlone: Boolean = false): Boolean {
    if (!stream.downloadable || facts.filmedOffScreen || facts.threeD) return false
    if (facts.height != null && facts.height > wish.maxHeight) return false
    if (facts.seeders == 0 && !evenAlone && needsPeople(stream)) return false
    return fitsSize(stream, facts, wish)
}

private fun fitsSize(stream: StreamItem, facts: StreamFacts, wish: SmartWish): Boolean {
    val limit = wish.limitBytes ?: return true
    facts.sizeBytes?.let { return it <= limit }
    if (!wish.enforceHlsLimit) return false
    val url = (stream.source as? StreamSource.Url)?.url ?: return false
    return url.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)
}

/**
 * The resolution counts most, then where the file was made from, then the size (within the
 * limit more is better). What spoils a file (a dub, no source for it, burnt-in subtitles in
 * another language) costs more than one step of resolution.
 */
private fun score(facts: StreamFacts, wish: SmartWish): Int {
    var points = when (facts.height) {
        null -> 150
        2160 -> 400
        1440 -> 330
        1080 -> 300
        720 -> 200
        else -> 100
    }
    points += facts.made.points
    val size = facts.sizeBytes
    if (size != null) {
        val whole = wish.limitBytes ?: NO_LIMIT_SCALE
        points += (30 * (size.toDouble() / whole).coerceIn(0.0, 1.0)).toInt()
        val enough = when (facts.height) {
            2160 -> 8.0
            1440 -> 4.5
            1080 -> 2.5
            720 -> 1.2
            else -> null
        }
        if (enough != null) {
            val minutes = wish.minutes ?: if (wish.movie) 110 else 45
            val megabits = size * 8.0 / (minutes * 60) / 1_000_000
            if (megabits < enough) points -= (120 * (1 - megabits / enough)).toInt()
        }
    }
    if (facts.hevc) points += 10
    // Many phones have no decoder for it: it plays, but on the processor.
    if (facts.av1) points -= 40
    // Without a basis every other screen can show, its colours are wrong there.
    if (facts.onlyDolbyVision) points -= 60
    if (wish.subtitles.any { facts.severalSubtitles || it.substringBefore('-') in facts.subtitles }) points += 20
    when (facts.cached) {
        true -> points += 40
        false -> points -= 150
        null -> Unit
    }
    // Seeders say nothing about a file that is ready already.
    if (facts.cached != true && facts.seeders != null) {
        if (facts.seeders == 0) points -= 100 else if (facts.seeders < 4) points -= 40
    }
    if (facts.isForeignDub(wish.languages)) points -= 250
    if (facts.burntIn != null && facts.burntIn !in wish.languages && wish.subtitles.none { it.substringBefore('-') == facts.burntIn }) points -= 200
    return points
}

/** A torrent comes from the people who share it: without enough of them nothing arrives. */
private fun needsPeople(stream: StreamItem) = stream.source is StreamSource.Torrent

/**
 * A torrent hardly anybody shares takes hours or never ends: a lower resolution (100 points a
 * step) that many share is the better download. The numbers are what the addon last heard of,
 * often a day old, so a few people more or less say little.
 */
private fun peoplePoints(seeders: Int?): Int = when {
    seeders == null -> -60
    seeders < 3 -> -260
    seeders < 6 -> -160
    seeders < 12 -> -60
    seeders < 25 -> -20
    else -> 0
}

/** Less than one step of resolution: an episode that had to be taken smaller does not make the next ones small. */
private const val WORKED_POINTS = 60

/** Two steps of resolution, or a dub in another language. */
private const val MUCH_WORSE = 220

/** Streams to try after the best one (the core takes no more). */
private const val OTHERS = 4

/** With no limit the points for size go up to this. */
private const val NO_LIMIT_SCALE = 40_000_000_000L

// ------------------------------------------------------------------------------------------
// What a stream's texts say
// ------------------------------------------------------------------------------------------

/** What the file was made from. */
internal enum class MadeFrom(val points: Int, vararg val names: String) {
    REMUX(60, "remux", "bdremux"),
    WEBRIP(35, "webrip", "web rip"),
    WEB(45, "web dl", "webdl", "web"),
    BLURAY(50, "bluray", "blu ray", "bdrip", "brrip", "bdmux"),
    HDTV(15, "hdtv", "pdtv", "tvrip", "hdtvrip"),
    DVD(5, "dvdrip", "dvd", "dvd5", "dvd9"),
    UNKNOWN(25),
}

internal class StreamFacts(
    val height: Int?,
    val sizeBytes: Long?,
    val made: MadeFrom,
    /** CAM, telesync and the like, or a screener. */
    val filmedOffScreen: Boolean,
    val threeD: Boolean,
    val hevc: Boolean,
    val av1: Boolean,
    val onlyDolbyVision: Boolean,
    /** The file is ready (true) or has to be fetched first (false); null: not said. */
    val cached: Boolean?,
    val seeders: Int?,
    /** The languages of its subtitles, as far as it names them. */
    val subtitles: Set<String>,
    val severalSubtitles: Boolean,
    /** The language of subtitles that are part of the picture; "?": not said. Null: there are none. */
    val burntIn: String?,
    /** Audio languages it names (2-letter codes; "?" for one not known here). */
    val audio: Set<String>,
    /** "Dual audio", "Multi": the original sound is most likely among them. */
    val severalLanguages: Boolean,
    /** All that is said about the file: lower case words with single spaces, one also before and after. */
    val words: String,
) {
    fun isForeignDub(understood: Set<String>): Boolean =
        audio.isNotEmpty() && !severalLanguages && audio.none { it in understood || it in ORIGINAL_SOUND }

    private companion object {
        /** Films are hardly ever dubbed into these: such a tag means the original sound. */
        val ORIGINAL_SOUND = setOf("ja", "ko", "zh")
    }
}

internal fun factsOf(stream: StreamItem, title: String): StreamFacts {
    val name = stream.name.orEmpty()
    val description = stream.description.orEmpty()
    val titleWords = words(title)
    // The addon's label is about the file only; the other lines can start with the title's name.
    val label = words(name)
    val lines = (listOfNotNull(stream.filename) + description.lines()).map { aboutTheFile(it, titleWords) }
    val text = lines.joinToString(" ", prefix = " ", postfix = " ")
    val all = " $label$text"
    fun says(vararg names: String) = names.any { " $it " in all }

    val dolbyVision = says("dv", "dovi", "dolby vision")
    return StreamFacts(
        height = heightIn(" $label ") ?: heightIn(text),
        sizeBytes = stream.sizeBytes?.takeIf { it > 0 } ?: sizeIn(description) ?: sizeIn(name),
        made = MadeFrom.entries.firstOrNull { made -> made.names.any { " $it " in all } } ?: MadeFrom.UNKNOWN,
        // The label can be the title ("Cam"): then only the rest counts.
        filmedOffScreen = OFF_SCREEN.any { " $it " in text || (" $it " in " $label " && " $it " !in " $titleWords ") },
        threeD = says("3d", "hsbs", "h sbs", "half sbs", "hou", "half ou"),
        hevc = says("hevc", "x265", "h265", "h 265", "x 265"),
        av1 = says("av1"),
        onlyDolbyVision = dolbyVision && !says("hdr", "hdr10", "hdr10plus", "hdr10p"),
        cached = cachedIn(name, titleWords) ?: cachedIn(description, titleWords),
        seeders = SEEDERS.firstNotNullOfOrNull { it.find(description)?.groupValues?.get(1)?.toIntOrNull() },
        subtitles = stream.subtitles.mapTo(HashSet()) { languageTag(it.lang).substringBefore('-') } + subtitlesIn(all),
        severalSubtitles = SEVERAL_SUBTITLES.any { " $it " in all },
        burntIn = BURNT_IN.entries.firstOrNull { " ${it.key} " in text }?.value,
        audio = flagsIn(description) + flagsIn(name) + LANGUAGE_WORDS.filterKeys { " $it " in text }.values,
        severalLanguages = says("multi", "dual", "dual audio", "multi audio", "multi5", "multi6"),
        words = all,
    )
}

/** Lower case words with single spaces: "Some.Show.S01E02.WEB-DL" -> "some show s01e02 web dl". */
private fun words(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        if (c.isLetterOrDigit()) out.append(c.lowercaseChar()) else if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
    }
    return out.trimEnd().toString()
}

/** The words of a line that are about the file, without the title before the year, the episode or the resolution. */
private fun aboutTheFile(line: String, titleWords: String): String {
    val text = words(line.trim().replace(FILE_ENDING, ""))
    val marker = AFTER_THE_TITLE.find(text)
    if (marker != null) return text.substring(marker.range.first)
    return if (titleWords.isNotEmpty() && (text == titleWords || text.startsWith("$titleWords "))) text.removePrefix(titleWords).trim() else text
}

private val FILE_ENDING = Regex("\\.(?:mkv|mp4|m4v|avi|ts|m2ts|mts|webm|mov|wmv|mpg)$", RegexOption.IGNORE_CASE)
private val AFTER_THE_TITLE = Regex("\\b(?:(?:19|20)\\d\\d|s\\d{1,2} ?e\\d{1,3}|s\\d{1,2}|\\d{1,2}x\\d{2,3}|season \\d{1,2}|2160p|1080p|720p|480p)\\b")

/** The lines of the picture. "1080p" before "4K": "4K remastered 1080p" is a 1080p file. */
private fun heightIn(text: String): Int? {
    for ((height, names) in HEIGHTS) if (names.any { it in text }) return height
    return null
}

private val HEIGHTS = listOf(
    4320 to listOf(" 4320p ", "x4320 "),
    2160 to listOf(" 2160p ", " 2160i ", "x2160 "),
    1440 to listOf(" 1440p "),
    1080 to listOf(" 1080p ", " 1080i ", "x1080 "),
    720 to listOf(" 720p ", " 720i ", "x720 "),
    576 to listOf(" 576p ", " 576i "),
    480 to listOf(" 480p ", " 480i "),
    360 to listOf(" 360p ", " 240p "),
    2160 to listOf(" 4k ", " uhd "),
    4320 to listOf(" 8k "),
    1440 to listOf(" 2k ", " qhd "),
    1080 to listOf(" fhd ", " full hd "),
)

private val OFF_SCREEN = listOf(
    "cam", "camrip", "hdcam", "ts", "hdts", "telesync", "tc", "hdtc", "telecine", "scr", "screener", "dvdscr", "webscreener",
    "predvd", "predvdrip", "r5",
)
private val SEVERAL_SUBTITLES = listOf("multi sub", "multi subs", "multisub", "multisubs", "msub", "msubs", "multiple subs", "multiple subtitles", "multi subtitles")
private val BURNT_IN = mapOf("korsub" to "ko", "vostfr" to "fr", "subfrench" to "fr", "hc" to "?", "hardsub" to "?", "hardsubs" to "?", "hardsubbed" to "?", "hardcoded" to "?")
private val SUBTITLE_WORDS = setOf("sub", "subs", "subtitle", "subtitles", "softsub", "softsubs")

/** The languages that stand beside a word for subtitles: "eng subs", "Sub Ita", "Romanian subtitles". */
private fun subtitlesIn(words: String): Set<String> {
    val out = HashSet<String>()
    val all = words.trim().split(' ')
    for ((at, word) in all.withIndex()) {
        if (word == "esub" || word == "esubs" || word == "engsub" || word == "engsubs") out += "en"
        if (word !in SUBTITLE_WORDS) continue
        // (A code of two letters can be any word.)
        fun language(at: Int) = all.getOrNull(at)?.takeIf { it.length > 2 }?.let { languageTag(it).substringBefore('-') }?.takeIf { it.length == 2 }
        language(at - 1)?.let(out::add)
        // ("Subs: ENG ITA FRE")
        var after = at + 1
        while (true) out += language(after++) ?: break
    }
    return out
}

private val SEEDERS = listOf(
    Regex("(?:👤|👥|🌱)\\s*(\\d+)"),
    Regex("\\bseed(?:er)?s?\\W{0,3}(\\d+)", RegexOption.IGNORE_CASE),
    Regex("\\b(\\d+)\\s*seed", RegexOption.IGNORE_CASE),
)

private const val SIZE = "(\\d+(?:[.,]\\d+)?)\\s?([KMGT])i?B\\b"
private val MARKED_SIZE = Regex("💾\\s*$SIZE", RegexOption.IGNORE_CASE)
private val ANY_SIZE = Regex("\\b$SIZE", RegexOption.IGNORE_CASE)

/**
 * The file's size in an addon's text: the one behind the disk sign (a season pack can name the
 * whole pack's too), else the first. Addons count 1024 MB to the GB, whatever they call it.
 */
internal fun sizeIn(text: String): Long? {
    val match = MARKED_SIZE.find(text) ?: ANY_SIZE.find(text) ?: return null
    val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val unit = when (match.groupValues[2].uppercase()) {
        "K" -> 1L shl 10
        "M" -> 1L shl 20
        "G" -> 1L shl 30
        else -> 1L shl 40
    }
    return (number * unit).toLong().takeIf { it > 0 }
}

private val HAS_IT = Regex("\\[[A-Za-z]{2,3}\\+\\]|⚡|\\bcached\\b|\\binstant\\b", RegexOption.IGNORE_CASE)
private val HAS_TO_FETCH = Regex("\\bdownload\\]|⬇|⏳|\\buncached\\b|\\bnot cached\\b", RegexOption.IGNORE_CASE)

/** (A film can be called "Instant Family": what is one of its [titleWords] says nothing.) */
private fun cachedIn(text: String, titleWords: String): Boolean? = when {
    HAS_TO_FETCH.containsMatchIn(text) -> false
    HAS_IT.findAll(text).any { " ${it.value.lowercase()} " !in " $titleWords " } -> true
    else -> null
}

/** The languages of the flags in a text ("🇬🇧 / 🇮🇹"): a flag is two "regional indicator" letters. */
private fun flagsIn(text: String): Set<String> {
    var out: MutableSet<String>? = null
    var i = 0
    while (i + 3 < text.length) {
        val first = indicator(text, i)
        val second = if (first == null) null else indicator(text, i + 2)
        if (first == null || second == null) {
            i++
            continue
        }
        val set = out ?: HashSet<String>().also { out = it }
        set += COUNTRY_LANGUAGE["$first$second"] ?: "?"
        i += 4
    }
    return out ?: emptySet()
}

/** The language of the flag that starts at [at], in English. Null: there is no flag, or not one known here. */
internal fun languageOf(text: String, at: Int): String? {
    val first = indicator(text, at) ?: return null
    val second = indicator(text, at + 2) ?: return null
    return LANGUAGE_NAMES[COUNTRY_LANGUAGE["$first$second"] ?: return null]
}

private val LANGUAGE_NAMES = mapOf(
    "en" to "English", "fr" to "French", "de" to "German", "it" to "Italian", "es" to "Spanish", "pt" to "Portuguese", "pl" to "Polish", "nl" to "Dutch",
    "ru" to "Russian", "uk" to "Ukrainian", "tr" to "Turkish", "he" to "Hebrew", "ar" to "Arabic", "hi" to "Hindi", "ja" to "Japanese", "ko" to "Korean",
    "zh" to "Chinese", "sv" to "Swedish", "no" to "Norwegian", "da" to "Danish", "fi" to "Finnish", "el" to "Greek", "hu" to "Hungarian", "cs" to "Czech", "ro" to "Romanian",
    "th" to "Thai", "vi" to "Vietnamese", "id" to "Indonesian", "bg" to "Bulgarian", "hr" to "Croatian", "sr" to "Serbian", "sk" to "Slovak", "sl" to "Slovenian",
    "lt" to "Lithuanian", "lv" to "Latvian", "et" to "Estonian", "fa" to "Persian",
)

/** The audio languages a stream names, in English, in the order they are written. */
internal fun languagesOf(stream: StreamItem, facts: StreamFacts): List<String> {
    val out = LinkedHashSet<String>()
    for (text in listOfNotNull(stream.description, stream.name)) {
        var i = 0
        while (i + 3 < text.length) {
            val flag = languageOf(text, i)
            if (flag != null) out += flag
            i += if (flag != null) 4 else 1
        }
    }
    val said = LANGUAGE_WORDS.keys.mapNotNull { word ->
        val at = facts.words.indexOf(" $word ")
        // "eng subs" is not what is spoken.
        if (at < 0 || facts.words.startsWith(" sub", at + word.length + 1)) null else at to (if (word == "tamil" || word == "telugu") word.replaceFirstChar { it.uppercaseChar() } else LANGUAGE_NAMES[LANGUAGE_WORDS[word]])
    }
    said.sortedBy { it.first }.mapNotNullTo(out) { it.second }
    return out.toList()
}

private fun indicator(text: String, at: Int): Char? {
    if (text[at] != '\uD83C') return null
    val low = text[at + 1]
    return if (low in '\uDDE6'..'\uDDFF') 'A' + (low - '\uDDE6') else null
}

private val COUNTRY_LANGUAGE = mapOf(
    "GB" to "en", "US" to "en", "AU" to "en", "CA" to "en", "IE" to "en", "NZ" to "en",
    "FR" to "fr", "DE" to "de", "AT" to "de", "IT" to "it", "ES" to "es", "MX" to "es", "AR" to "es",
    "PT" to "pt", "BR" to "pt", "PL" to "pl", "NL" to "nl", "RU" to "ru", "UA" to "uk", "TR" to "tr",
    "IL" to "he", "SA" to "ar", "AE" to "ar", "EG" to "ar", "IN" to "hi", "JP" to "ja", "KR" to "ko",
    "CN" to "zh", "TW" to "zh", "HK" to "zh", "SE" to "sv", "NO" to "no", "DK" to "da", "FI" to "fi",
    "GR" to "el", "HU" to "hu", "CZ" to "cs", "RO" to "ro", "TH" to "th", "VN" to "vi", "ID" to "id", "BG" to "bg", "HR" to "hr",
    "RS" to "sr", "SK" to "sk", "SI" to "sl", "LT" to "lt", "LV" to "lv", "EE" to "et", "IR" to "fa",
)

private val LANGUAGE_WORDS = mapOf(
    "english" to "en", "eng" to "en",
    "french" to "fr", "truefrench" to "fr", "vff" to "fr", "vfq" to "fr", "german" to "de",
    "italian" to "it", "ita" to "it", "spanish" to "es", "castellano" to "es", "latino" to "es",
    "portuguese" to "pt", "dublado" to "pt", "polish" to "pl", "pldub" to "pl", "lektor" to "pl",
    "dutch" to "nl", "russian" to "ru", "rus" to "ru", "ukrainian" to "uk", "ukr" to "uk", "turkish" to "tr",
    "hebrew" to "he", "arabic" to "ar", "hindi" to "hi", "tamil" to "hi", "telugu" to "hi",
    "japanese" to "ja", "korean" to "ko", "chinese" to "zh", "mandarin" to "zh",
    "hungarian" to "hu", "czech" to "cs",
)
