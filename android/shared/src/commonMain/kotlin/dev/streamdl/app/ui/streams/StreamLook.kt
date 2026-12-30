package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.placeOf

// What a stream says in one row: its quality, what kind of copy it is, and what is spoken in it. Addons
// write all of it as one text, each in its own way. Without any UI: see StreamLookTest.

internal class StreamLook(
    /** "4K", "1080p"; when that is not said the kind, short: "DVD"; empty: neither is known. */
    val quality: String,
    /** [quality] is how sharp it is, and not only its kind. */
    val sharp: Boolean,
    /** "Blu-ray remux, Dolby Vision", or what the addon wrote when that says nothing of the kind. */
    val kind: String,
    /** [kind] is one the app knows, and not what the addon wrote. */
    val known: Boolean,
    /** "English, French", or what else there is to know before it is chosen. */
    val under: String?,
    /** The rest, as its addon wrote it: the file's name first. */
    val written: String,
    /** [written], with the marks for what is [ready]. */
    val all: String,
    /** The file can be played at once (true) or has to be fetched first (false); null: not said. */
    val ready: Boolean?,
    /** As its addon writes it. */
    val size: String?,
    val height: Int,
    val sizeBytes: Long,
    val seeders: Int?,
)

/** [addon]: as it is called above its streams. [title]: of the film or show. */
internal fun lookOf(stream: StreamItem, addon: String, title: String): StreamLook {
    val source = stream.source
    val description = stream.description?.trim().orEmpty()
    // (A mark before the addon's name, "[AB+] Planet", is one of the facts.)
    val label = withoutAddon(stream.name?.replace(TAG, " ")?.replace(SIGN, " ")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString("  ").orEmpty(), addon)
    val facts = factsOf(stream, title)
    val (body, rest) = if (description.isEmpty()) "" to "" else splitDescription(description)
    val names = body.lines().map(::plain).filter { it.isNotEmpty() }
    val elsewhere = source is StreamSource.External
    // A page has no file: what its addon calls it is all there is.
    val name = (if (elsewhere) plain(label).ifEmpty { names.firstOrNull() } else names.firstOrNull() ?: stream.filename)
        ?: plain(label).ifEmpty { addon }
    val amount = (MARKED.find(description) ?: SIZE.find(description))?.groupValues
    val (quality, kind) = if (elsewhere) "" to "" else kindOf(facts, "$label $name ${stream.filename.orEmpty()}", pack = stream.kind != "movie" && (names + stream.filename.orEmpty()).any(::isWholeSeason))
    val languages = languagesOf(stream, facts)
    // What says that it is ready, or not, is shown in the app's own way.
    fun unmarked(text: String) = if (facts.cached == null || !text.contains(MARK)) text else plain(text.replace(MARK) { if (it.value.lowercase() in title.lowercase()) it.value else " " })
    val sharp = facts.height != null && !facts.filmedOffScreen
    // (Only what is not in the row already.)
    val rests = rest.lines().map { plain(it.replace(SIZE, " ").replace(PEOPLE, " "), flags = languages.size > MOST_LANGUAGES) }
    val lines = listOf(stream.filename.orEmpty(), name) + names + plain(label).takeUnless { l -> l.split(' ').all { it.isEmpty() || PLAIN_FACT.matches(it) } }.orEmpty() + rests
    val shown = kind.ifEmpty { if (name.equals(quality, ignoreCase = true)) addon else unmarked(name).ifEmpty { addon } }
    fun joined(all: List<String>) = all.filter { line -> line.isNotEmpty() && all.none { it != line && line in it } && line != shown }.distinct().joinToString("   ")
    return StreamLook(
        quality = quality, sharp = sharp, kind = shown, known = kind.isNotEmpty(),
        under = when (source) {
            is StreamSource.External -> "Opens ${placeOf(source.url)}"
            is StreamSource.Unsupported -> source.reason
            else -> spokenIn(languages, facts.words)
        },
        written = joined(lines.map(::unmarked)), all = joined(lines + (TAG.findAll(stream.name.orEmpty()) + SIGN.findAll("${stream.name} $description")).map { it.value.trim('[', ']') }), ready = facts.cached,
        size = amount?.let { "${it[1]}\u00A0${it[2].uppercase()}B" } ?: stream.sizeBytes?.takeIf { it > 0 }?.let(::formatBytes),
        height = if (sharp) facts.height ?: 0 else 0, sizeBytes = facts.sizeBytes ?: 0, seeders = facts.seeders,
    )
}

/** What a file was made from. [short]: in the place of its quality, when that is not said; [alone]: when there is nothing else to say of it. */
private enum class Source(val short: String, val word: String, val alone: String, vararg val names: String) {
    Early("SCR", "Advance copy", "Advance copy", "scr", "screener", "dvdscr", "webscreener"),
    Cinema("CAM", "Filmed in a cinema", "Filmed in a cinema"),
    Dvd("DVD", "DVD", "Copied from a DVD", "dvdrip", "dvd", "dvd5", "dvd9", "dvdremux", "dvdr"),
    Web("Web", "Web", "From the web", "web dl", "webdl", "web", "webrip", "web rip", "webmux"),
    Television("TV", "Recorded from television", "Recorded from television", "hdtv", "pdtv", "sdtv", "uhdtv", "tvrip", "hdtvrip", "satrip", "dvbrip", "dsr", "dvb"),
    Remux("Blu-ray", "Blu-ray remux", "Blu-ray remux", "remux", "bdremux"),
    BluRay("Blu-ray", "Blu-ray", "Copied from a Blu-ray", "bluray", "blu ray", "bdrip", "brrip", "bdmux", "bdmv", "bd", "bd25", "bd50"),
    Tape("VHS", "Copied from a tape", "Copied from a tape", "vhs", "vhsrip"),
}

/**
 * The quality of a file ("4K", or "DVD" when it is not said) and its kind in words ("Blu-ray remux, Dolby Vision"; empty:
 * nothing of it is known). [text]: all that is written of it, as it is. [pack]: it is one of a whole season.
 */
internal fun kindOf(facts: StreamFacts, text: String, pack: Boolean): Pair<String, String> {
    fun says(vararg names: String) = names.any { " $it " in facts.words }
    val source = when {
        facts.filmedOffScreen -> if (says(*Source.Early.names)) Source.Early else Source.Cinema
        else -> Source.entries.firstOrNull { says(*it.names) }
    }
    val more = listOfNotNull(
        "Dolby Vision".takeIf { says("dv", "dovi", "dolby vision") },
        if (HDR_PLUS.containsMatchIn(text)) "HDR10+" else "HDR".takeIf { says("hdr", "hdr10", "hlg") },
        "3D".takeIf { facts.threeD },
        "director\u2019s cut".takeIf { says("directors cut", "director s cut") },
        "extended".takeIf { says("extended") },
        "uncut".takeIf { says("uncut", "unrated") },
        "restored".takeIf { says("restored", "remastered") },
        "whole season".takeIf { pack },
    )
    val height = facts.height.takeIf { !facts.filmedOffScreen }
    val words = when {
        source == null -> more
        // Its short word is in front already.
        height == null && more.isNotEmpty() && source.word == source.short -> more
        height == null && more.isEmpty() -> listOf(source.alone)
        else -> listOf(source.word) + more
    }
    val quality = when (height) {
        null -> source?.short.orEmpty()
        2160 -> "4K"
        4320 -> "8K"
        else -> "${height}p"
    }
    return quality to words.joinToString(", ").replaceFirstChar { it.uppercaseChar() }
}

/** The name of a file or a folder that says a season, and none of its episodes. */
private fun isWholeSeason(name: String): Boolean = SEASON.containsMatchIn(name) && !EPISODE.containsMatchIn(name)

/** "English, French", "English and 6 more". Null: it is not said. */
internal fun spokenIn(languages: List<String>, words: String): String? {
    val several = SEVERAL.containsMatchIn(words)
    return when {
        languages.isEmpty() -> "Several languages".takeIf { several }
        languages.size > MOST_LANGUAGES -> "${languages.firstOrNull { it == "English" } ?: languages.first()} and ${languages.size - 1} more"
        languages.size == 1 && several -> "${languages[0]} and more"
        else -> languages.joinToString(", ")
    }
}

/** So many are named one by one. */
private const val MOST_LANGUAGES = 3

/** [text] without the small pictures addons put before each fact; a flag becomes its language, or goes as well (without [flags]). */
internal fun plain(text: String, flags: Boolean = true): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val flag = if (c == '\uD83C' && i + 3 < text.length) languageOf(text, i) else null
        when {
            flag != null -> {
                out.append(' ').append(if (flags) flag else "").append(' ')
                i += 4
            }
            // The pictures beyond the first plane, and the older ones; what joins and colours them.
            c.isHighSurrogate() -> {
                out.append("  ")
                i += 2
            }
            c in '\u2600'..'\u27BF' || c in '\u2B00'..'\u2BFF' || c == '\u23F3' || c == '\u26A1' -> {
                out.append("  ")
                i++
            }
            c == '\uFE0F' || c == '\u200D' -> i++
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString().replace(JOINTS, ", ").replace(DOTS, "  ").trim(' ', '\u00A0', '·', '|', '/', ',', '-').replace(GAPS, "  ")
}

private const val AMOUNT = "(\\d+(?:[.,]\\d+)?)\\s?([KMGT])i?B\\b"
private val SIZE = Regex("\\b$AMOUNT", RegexOption.IGNORE_CASE)
private val MARKED = Regex("💾\\s*$AMOUNT", RegexOption.IGNORE_CASE)
private val PEOPLE = Regex("(?:👤|👥|🌱)\\s*\\d+|\\bseed(?:er)?s?\\W{0,3}\\d+|\\b\\d+\\s*seed(?:er)?s?\\b", RegexOption.IGNORE_CASE)

/** "[AB+]" before an addon's name: where the file is, and if it is there already. */
private val TAG = Regex("\\[[A-Za-z]{2,4}(?:[+⚡⏳]| download)?]", RegexOption.IGNORE_CASE)
private val MARK = Regex("\\[[A-Za-z]{2,4}(?:[+⚡⏳]| download)]|[\\[(]?\\b(?:(?:un|not )?cached|instant)\\b[])]?", RegexOption.IGNORE_CASE)
private val SIGN = Regex("[⚡⏳⬇]\\uFE0F?")
private val HDR_PLUS = Regex("\\bHDR10(?:\\+|P\\b|PLUS)", RegexOption.IGNORE_CASE)
private val SEASON = Regex("\\bS\\d{1,2}\\b|\\bSeasons?[ ._-]?\\d|\\bComplete[ ._-](?:Series|Season)", RegexOption.IGNORE_CASE)
private val EPISODE = Regex("\\bS\\d{1,2}[ ._-]*E\\d|\\b\\d{1,2}x\\d{2}\\b|\\bE(?:pisode|p)?[ ._-]?\\d", RegexOption.IGNORE_CASE)
private val SEVERAL = Regex(" (?:multi\\d?|dual) (?!subs?\\b)")

/** What a row says in its own way. */
private val PLAIN_FACT = Regex("\\d{3,4}p|[48]k|uhd|fhd|hd|sd|hdr(?:10)?\\+?|dv|3d|web(?:-?dl|-?rip)?|blu-?ray|b[dr]rip|remux|dvd(?:rip)?|hdtv|hevc|[xh]\\.?26[45]|cam", RegexOption.IGNORE_CASE)

/** Between two flags. */
private val JOINTS = Regex(" +/ +")
private val DOTS = Regex("\\s+[·•|]\\s+")
private val GAPS = Regex("[ \\u00A0]{2,}")

/**
 * The streams that are shown, and those that wait behind one line at the end: what has to be fetched first, when others
 * are [ready]. What says nothing of it is always shown, and what [stays].
 */
internal fun <T> List<T>.folded(ready: (T) -> Boolean?, stays: (T) -> Boolean): Pair<List<T>, List<T>> =
    if (none { ready(it) == true }) this to emptyList() else partition { ready(it) != false || stays(it) }

/** In what order the streams are listed. */
internal enum class StreamOrder(val label: String) {
    /** As the user has put the addons, each with its own order. */
    Addons("Addon order"),
    Quality("Best quality"),
    Largest("Largest"),
    Smallest("Smallest"),
    People("Most seeders"),
}

/** Those alike stay in the order of the addons. */
internal fun <T> List<T>.inOrder(order: StreamOrder, look: (T) -> StreamLook): List<T> = when (order) {
    StreamOrder.Addons -> this
    StreamOrder.Quality -> sortedWith(compareByDescending<T> { look(it).height }.thenByDescending { look(it).sizeBytes })
    StreamOrder.Largest -> sortedByDescending { look(it).sizeBytes }
    StreamOrder.Smallest -> sortedBy { look(it).sizeBytes.takeIf { size -> size > 0 } ?: Long.MAX_VALUE }
    StreamOrder.People -> sortedByDescending { look(it).seeders ?: 0 }
}
