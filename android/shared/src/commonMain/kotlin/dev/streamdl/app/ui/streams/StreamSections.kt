package dev.streamdl.app.ui.streams

import androidx.compose.foundation.layout.size
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource

// The streams of a video by addon, without any UI: see StreamSectionsTest.

/** One addon's part of the sheet. */
data class StreamSection(
    /** Not the addon's address: that can hold the user's keys, and keys of rows are saved. */
    val key: String,
    /** With a number behind it when addons before it have the same name. */
    val addonName: String,
    val addonUrl: String,
    /** What it answered. */
    val group: StreamGroup? = null,
    /** How many answers are still to come. */
    val waiting: Int = 1,
) {
    val streams get() = group?.streams.orEmpty()
    val error get() = group?.error
    val pending get() = waiting > 0

    /** There is something of it to show. */
    val filled get() = streams.isNotEmpty() || error != null
}

/**
 * The addons that are asked, in the order of the user's list. An addon can be there twice (it
 * gives streams with the title's details, and is asked for more): that is one section.
 */
fun startSections(names: List<String>, urls: List<String>): List<StreamSection> {
    val asked = LinkedHashMap<String, StreamSection>()
    val seen = HashMap<String, Int>()
    names.forEachIndexed { i, name ->
        val url = urls.getOrElse(i) { "$i" }
        val known = asked[url]
        asked[url] = if (known != null) {
            known.copy(waiting = known.waiting + 1)
        } else {
            val number = (seen[name] ?: 0) + 1
            seen[name] = number
            StreamSection("$i:$name", if (number > 1) "$name $number" else name, url)
        }
    }
    return asked.values.toList()
}

/** With one more answer. */
fun List<StreamSection>.answered(group: StreamGroup): List<StreamSection> {
    val at = indexOfFirst { it.addonUrl == group.addonUrl }
    if (at < 0) return this + StreamSection("$size:${group.addonName}", group.addonName, group.addonUrl, group, waiting = 0)
    return mapIndexed { i, section ->
        if (i != at) return@mapIndexed section
        val streams = (section.streams + group.streams).distinctBy { it.id }
        // Streams that are there count more than a second question that failed.
        section.copy(group = group.copy(streams = streams, error = (group.error ?: section.error).takeIf { streams.isEmpty() }), waiting = (section.waiting - 1).coerceAtLeast(0))
    }
}

/** Not a page for the browser. */
val StreamItem.playsHere: Boolean get() = playable && source !is StreamSource.External

/** The addons that only have pages for the browser come last: a television has none, or none for a remote. */
fun List<StreamSection>.pagesLast(): List<StreamSection> = sortedBy { s -> s.streams.isNotEmpty() && s.streams.all { it.source is StreamSource.External } }

/** No more answers come, of these addons. */
fun List<StreamSection>.finished(which: (StreamSection) -> Boolean = { true }): List<StreamSection> = map { if (which(it)) it.copy(waiting = 0) else it }

/** Those at [urls] are asked once more: they are loading, in their places. */
fun List<StreamSection>.askedAgain(urls: Set<String>): List<StreamSection> = map { if (it.addonUrl in urls) it.copy(group = null, waiting = 1) else it }

/** Why there is nothing, when not one addon could be asked: the reason if it is the same for all. */
fun commonFailure(sections: List<StreamSection>): String? {
    if (sections.isEmpty() || sections.any { it.error == null }) return null
    return sections.mapNotNull { it.error }.distinct().singleOrNull() ?: "your addons did not answer"
}

/** One of the buttons above the list: an addon, or all of them ([key] null). */
data class AddonChoice(
    val key: String?,
    val label: String,
    /** How many streams; null while it has not answered, and when it could not. */
    val count: Int?,
    val pending: Boolean = false,
    /** False: it answered, and has nothing. */
    val enabled: Boolean = true,
    /** It could not be asked; its part of the list says why. */
    val failed: Boolean = false,
)

/**
 * The buttons to see one addon's streams alone; empty when there is nothing to choose. While
 * addons are being asked every one keeps its place, so that no button moves away under a finger;
 * those that have nothing go when all have answered.
 */
fun addonChoices(sections: List<StreamSection>, loading: Boolean): List<AddonChoice> {
    val shown = if (loading) sections else sections.filter { it.filled }
    if (shown.size < 2 || shown.none { it.filled || it.pending }) return emptyList()
    val short = shown.map { shortName(it.addonName) }
    val all = AddonChoice(null, "All", shown.sumOf { it.streams.size })
    return listOf(all) + shown.mapIndexed { i, section ->
        AddonChoice(
            section.key,
            // "Planet | SampleHost" and "Planet | Mine" need their whole names.
            label = if (short.count { it == short[i] } > 1) section.addonName else short[i],
            count = section.streams.size.takeIf { it > 0 || (!section.pending && section.error == null) },
            pending = section.pending,
            enabled = section.pending || section.filled,
            failed = !section.pending && section.error != null,
        )
    }
}

/** "Planet | SampleHost" -> "Planet": who runs the addon does not fit on a button. */
private fun shortName(name: String): String = name.substringBefore(" | ").trim().ifEmpty { name }

/** What may stand between an addon's name and the rest. */
private val BETWEEN = charArrayOf(' ', '\u00A0', '\t', '\n', '·', '•', '|', ':', '-', '–', '—')

/** A stream's [name] without the name of its addon in front, which stands above its streams already: "Planet 4K" -> "4K". */
fun withoutAddon(name: String, addon: String): String {
    for (known in listOf(addon.trim(), shortName(addon))) {
        if (known.isEmpty() || !name.startsWith(known, ignoreCase = true)) continue
        val rest = name.substring(known.length)
        // "Planets", "Planet+": another name.
        if (rest.isEmpty() || rest[0] in BETWEEN) return rest.trimStart(*BETWEEN)
    }
    return name
}
