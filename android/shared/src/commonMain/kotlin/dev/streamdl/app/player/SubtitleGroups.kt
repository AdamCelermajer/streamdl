package dev.streamdl.app.player

/** What a subtitle track is made for, when it is not all that is said. */
enum class SubtitleKind(val words: String) { Hearing("For the hard of hearing"), Foreign("Only foreign speech") }

/** What the name of a track says about it ("English SDH", "Forced"); null: nothing of the kind. */
fun subtitleKind(name: String?): SubtitleKind? = when {
    name == null -> null
    FOREIGN.containsMatchIn(name) -> SubtitleKind.Foreign
    HEARING.containsMatchIn(name) -> SubtitleKind.Hearing
    else -> null
}

private val FOREIGN = Regex("\\bforced\\b|\\bforeign\\b", RegexOption.IGNORE_CASE)
private val HEARING = Regex("\\bsdh\\b|\\bcc\\b|\\bhearing\\b|\\bhoh\\b", RegexOption.IGNORE_CASE)

/** One of the subtitle tracks in a language: where it is from, and what else tells it from the others. [format]: "SRT", where it is known. */
data class SubtitleVersion(val id: Int, val name: String, val detail: String?, val kind: SubtitleKind?, val format: String? = null)

/** A language and its subtitle tracks. [own]: one of the favorites ([favoriteLanguages]). [native]: its name in the language itself. */
data class SubtitleGroup(val language: String, val own: Boolean, val versions: List<SubtitleVersion>, val native: String = language) {
    /** The one that is shown when only the language is chosen: all that is said, and nothing else. */
    val usual: SubtitleVersion get() = versions.minBy { when (it.kind) { null -> 0; SubtitleKind.Hearing -> 1; SubtitleKind.Foreign -> 2 } }
}

/**
 * The subtitle tracks by language: those of [own] first and in that order, the others by name, and at the end those of
 * which nobody says the language. In one language the tracks of the video come first, then the addons' as they came.
 */
fun subtitleGroups(tracks: List<PlayerTrack>, own: List<String>): List<SubtitleGroup> {
    fun base(code: String) = languageTag(code).substringBefore('-')
    val mine = own.filter { it.isNotBlank() }.map(::base).distinct()
    fun place(track: PlayerTrack) = track.info?.language?.let { mine.indexOf(base(it)) } ?: -1
    return tracks.groupBy { it.info?.languageName }.entries
        .sortedWith(compareBy({ (_, all) -> place(all.first()).let { if (it < 0) mine.size else it } }, { (name, _) -> name == null }, { (name, _) -> name }))
        .map { (name, all) ->
            val native = all.first().info?.language?.let(::nativeLanguageName) ?: name ?: UNKNOWN_LANGUAGE
            SubtitleGroup(name ?: UNKNOWN_LANGUAGE, own = place(all.first()) >= 0, versions(all.sortedBy { it.info?.addon != null }), native)
        }
}

/** The same for a list of the languages by their own names: those that are not [SubtitleGroup.own] in the order of these. */
fun List<SubtitleGroup>.byNativeName(): List<SubtitleGroup> =
    sortedWith(compareBy({ !it.own }, { it.language == UNKNOWN_LANGUAGE }, { if (it.own) "" else alphabetical(it.native) }))

/** What the two parts of the menu are called, where there is something in both. */
const val FAVORITES = "Favorites"
const val OTHER_LANGUAGES = "Other languages"

private const val UNKNOWN_LANGUAGE = "Unknown language"

private fun versions(tracks: List<PlayerTrack>): List<SubtitleVersion> {
    val all = tracks.map { track ->
        val info = track.info
        val label = info?.label?.trim()?.takeIf { it.isNotEmpty() && it != info.addon && !it.equals(info.languageName, ignoreCase = true) }
        SubtitleVersion(track.id, info?.addon ?: "From the video", info?.kind?.words ?: label, info?.kind, info?.format)
    }
    val same = all.groupBy { it.name to it.detail }
    return all.map { version ->
        val alike = same.getValue(version.name to version.detail)
        if (alike.size < 2) version else version.copy(name = (alike.indexOf(version) + 1).let { n -> if (version.name.last().isDigit()) "${version.name} ($n)" else "${version.name} $n" })
    }
}
