package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.placeOf

// What a stream says in one low row: its quality, its name, and a line of facts. Addons write all of
// it as one text, each in its own way. Without any UI: see StreamLookTest.

internal class StreamLook(
    /** "4K", "1080p"; empty: it is not said. */
    val quality: String,
    /** "HDR" and the like. */
    val more: String?,
    val name: String,
    /** The addon, who shares it, the languages: what else it says. */
    val facts: List<String>,
    /** As its addon writes it. */
    val size: String?,
    val height: Int,
    val sizeBytes: Long,
    val seeders: Int,
)

/** [addon]: as it is called above its streams. [title]: of the film or show. */
internal fun lookOf(stream: StreamItem, addon: String, title: String): StreamLook {
    val source = stream.source
    val description = stream.description?.trim().orEmpty()
    // (A mark before the addon's name, "[AB+] Planet", is one of the facts.)
    val label = withoutAddon(stream.name?.replace(TAG, " ")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString("  ").orEmpty(), addon)
    val facts = factsOf(stream, title)
    val (body, rest) = if (description.isEmpty()) "" to "" else splitDescription(description)
    val names = body.lines().map(::plain).filter { it.isNotEmpty() }
    val elsewhere = source is StreamSource.External
    // A page has no file: what its addon calls it is all there is.
    val name = (if (elsewhere) plain(label).ifEmpty { names.firstOrNull() } else names.firstOrNull() ?: stream.filename)
        ?: plain(label).ifEmpty { addon }
    val text = "$label $name ${stream.filename.orEmpty()}"
    val written = (MARKED.find(description) ?: SIZE.find(description))?.groupValues
    return StreamLook(
        quality = when {
            facts.filmedOffScreen -> "CAM"
            facts.height == null -> ""
            facts.height == 2160 -> "4K"
            facts.height == 4320 -> "8K"
            else -> "${facts.height}p"
        },
        more = listOfNotNull("DV".takeIf { DOLBY.containsMatchIn(text) }, "HDR".takeIf { HDR.containsMatchIn(text) }, "3D".takeIf { facts.threeD }).joinToString(" ").ifEmpty { null },
        name = name,
        facts = buildList {
            add(addon)
            // "[AB+]": it is ready, or not.
            TAG.findAll(stream.name.orEmpty()).forEach { add(it.value.trim('[', ']')) }
            facts.seeders?.let { add(if (it == 1) "1 seeder" else "$it seeders") }
            if (elsewhere) add("Opens ${placeOf(source.url)}")
            (source as? StreamSource.Unsupported)?.let { add(it.reason) }
            (names.drop(if (elsewhere) 0 else 1) + rest.lines().map { plain(it.replace(SIZE, " ").replace(PEOPLE, " ")) })
                .filterTo(this) { it.isNotEmpty() && it != name && it !in this }
        },
        size = written?.let { "${it[1]}\u00A0${it[2].uppercase()}B" } ?: stream.sizeBytes?.takeIf { it > 0 }?.let(::formatBytes),
        height = facts.height ?: 0, sizeBytes = facts.sizeBytes ?: 0, seeders = facts.seeders ?: 0,
    )
}

/** [text] without the small pictures addons put before each fact; a flag becomes its language. */
internal fun plain(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val flag = if (c == '\uD83C' && i + 3 < text.length) languageOf(text, i) else null
        when {
            flag != null -> {
                out.append(' ').append(flag).append(' ')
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
private val TAG = Regex("\\[[A-Za-z]{2,4}[+⚡]?]")
private val HDR = Regex("\\bHDR(?:10)?(?:\\+|P|PLUS)?(?![A-Za-z])", RegexOption.IGNORE_CASE)
private val DOLBY = Regex("\\b(?:DV|DoVi|Dolby[ .]?Vision)\\b", RegexOption.IGNORE_CASE)

/** Between two flags. */
private val JOINTS = Regex(" +/ +")
private val DOTS = Regex("\\s+[·•|]\\s+")
private val GAPS = Regex("[ \\u00A0]{2,}")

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
    StreamOrder.People -> sortedByDescending { look(it).seeders }
}
