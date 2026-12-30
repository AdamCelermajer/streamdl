package dev.streamdl.app.player

/** What is known of a sound track. [channels]: 0 where nobody says it. [format]: "E-AC3". */
class SoundTrack(val id: Int, val language: String?, val label: String?, val channels: Int, val format: String?)

/**
 * The sound tracks as a menu lists them: "English, 5.1", the format apart from it, and below it what the file calls the
 * track, where that says more. Those that still read the same are counted.
 */
fun soundLines(tracks: List<SoundTrack>, chosen: Int?): List<MenuChoice> {
    val lines = tracks.mapIndexed { place, track ->
        val language = track.language?.let(::nativeLanguageName)
        // (Many names only say in figures and codes what is told here anyway.)
        val own = track.label?.trim()?.takeIf { it.isNotEmpty() && !TECHNICAL.containsMatchIn(it) && !isName(it, track.language) }
        val title = language ?: own ?: "Track ${place + 1}"
        MenuChoice(track.id, listOfNotNull(title, channelsName(track.channels)).joinToString(", "), own.takeIf { it != title }, track.id == chosen, track.format)
    }
    return lines.map { line ->
        val alike = lines.filter { it.title == line.title && it.detail == line.detail && it.format == line.format }
        if (alike.size < 2) line else line.copy(detail = listOfNotNull(line.detail, "${alike.indexOf(line) + 1} of ${alike.size}").joinToString(", "))
    }
}

private fun isName(label: String, language: String?): Boolean =
    language != null && (label.equals(languageName(language), ignoreCase = true) || label.equals(nativeLanguageName(language), ignoreCase = true))

private fun channelsName(count: Int): String? = when (count) {
    0 -> null
    1 -> "mono"
    2 -> "stereo"
    6 -> "5.1"
    7 -> "6.1"
    8 -> "7.1"
    else -> "$count channels"
}

private val TECHNICAL = Regex(
    "\\b[257]\\.[01]\\b|\\b(e-?)?ac-?3\\b|\\baac\\b|\\bdts\\b|\\btruehd\\b|\\batmos\\b|\\bflac\\b|\\bopus\\b|\\bstereo\\b|\\bmono\\b|\\bsurround\\b|\\bddp?\\b|kbps|kb/s", RegexOption.IGNORE_CASE,
)

/** VLC's name of a codec is four letters in a number, the first one lowest. */
internal fun soundFormat(fourLetters: Int): String? {
    val name = (0..3).map { (fourLetters shr (8 * it) and 0xFF).toChar() }.joinToString("").trim().lowercase()
    return when {
        name == "a52" -> "AC3"
        name == "eac3" -> "E-AC3"
        name == "mp4a" -> "AAC"
        name == "trhd" -> "TrueHD"
        name == "mlp" -> "MLP"
        name == "mpga" || name == "mp3" -> "MP3"
        name == "vorb" -> "Vorbis"
        name == "opus" -> "Opus"
        name in setOf("dts", "flac", "alac") -> name.uppercase()
        name == "araw" || name.length == 4 && name[0] in "suf" && name[1].isDigit() -> "PCM"
        else -> null
    }
}

/** What VLC calls a track: "SDH - [English]", "Track 2 - [Romanian]", "Track 3". */
internal fun trackOfName(name: String): Pair<String?, String?> {
    val language = Regex("\\[([^\\]]+)]\\s*$").find(name)
    val rest = (if (language != null) name.removeRange(language.range) else name).trim().removeSuffix("-").trim()
    return language?.groupValues?.get(1) to rest.takeIf { it.isNotEmpty() && !Regex("Track \\d+").matches(it) }
}
