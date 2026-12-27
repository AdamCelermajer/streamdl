package dev.streamdl.app.ui.detail

import dev.streamdl.app.ui.common.formatSpan
import dev.streamdl.app.ui.streams.runtimeMinutes

// What the page of a title says in words, without any UI: see TitleWordsTest.

/** "113 min", "1h 53min" -> "1 h 53 min"; what is no length stays as it is. */
internal fun lengthText(runtime: String?): String? {
    val minutes = runtimeMinutes(runtime) ?: return runtime?.trim()?.ifEmpty { null }
    return if (minutes % 60 == 0) "${minutes / 60}\u00A0h" else formatSpan(minutes * 60L)
}

private val YEARS = Regex("(\\d{4})\\s*[-–—]\\s*(\\d{4})?")

/** "2006-2022" -> "2006 to 2022", "2019-" -> "Since 2019". */
internal fun yearsText(years: String?): String? {
    val text = years?.trim()?.ifEmpty { null } ?: return null
    val (from, to) = YEARS.matchEntire(text)?.destructured ?: return text
    return if (to.isEmpty()) "Since $from" else if (to == from) from else "$from to $to"
}

private val ONLY_A_NUMBER = Regex("episode\\s+\\d+", RegexOption.IGNORE_CASE)

/** "3. Sintel"; an episode that has no name but its number is not numbered twice. */
internal fun episodeName(number: Int?, title: String): String = when {
    number == null -> title
    title.isBlank() -> "Episode $number"
    ONLY_A_NUMBER.matches(title.trim()) -> title.trim()
    else -> "$number. $title"
}

internal fun seasonName(season: Int) = if (season == 0) "Specials" else "Season $season"
