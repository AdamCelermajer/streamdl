package dev.streamdl.app.desktop.player

import dev.streamdl.app.player.languageName

/** What a sound track is called: its language, and under that how it sounds ("Surround 5.1"). */
internal fun soundNames(tracks: List<MpvTrack>): List<Pair<String, String?>> {
    val names = tracks.map { track ->
        val language = track.language?.let(::languageName)
        // (Many names only say in figures and codes what is told in words here.)
        val own = track.title?.trim()?.takeIf { it.isNotEmpty() && !it.equals(language, ignoreCase = true) && !TECHNICAL.containsMatchIn(it) }
        (language ?: own ?: "Track ${track.id}") to listOfNotNull(own.takeIf { language != null }, track.channels?.let(::channelsName)).joinToString(", ").ifEmpty { null }
    }
    return names.mapIndexed { place, name ->
        if (names.count { it == name } < 2) return@mapIndexed name
        // Told apart by how they are packed, else by their number.
        val alike = tracks.filterIndexed { other, _ -> names[other] == name }
        val codec = tracks[place].codec
        val more = if (alike.distinctBy { it.codec }.size == alike.size && codec != null) codecName(codec) else "${alike.indexOf(tracks[place]) + 1}"
        name.first to listOfNotNull(name.second, more).joinToString(", ")
    }
}

private val TECHNICAL = Regex("\\b[257]\\.[01]\\b|\\b(e-?)?ac-?3\\b|\\baac\\b|\\bdts\\b|\\btruehd\\b|\\bflac\\b|\\bopus\\b|\\bstereo\\b|\\bmono\\b|kbps", RegexOption.IGNORE_CASE)

private fun channelsName(count: Int) = when (count) {
    1 -> "Mono"
    2 -> "Stereo"
    6 -> "Surround 5.1"
    8 -> "Surround 7.1"
    else -> "$count channels"
}

private fun codecName(codec: String) = when {
    codec == "ac3" || codec == "eac3" -> if (codec == "ac3") "Dolby Digital" else "Dolby Digital Plus"
    codec == "truehd" -> "Dolby TrueHD"
    codec.startsWith("pcm") -> "PCM"
    else -> codec.uppercase()
}
