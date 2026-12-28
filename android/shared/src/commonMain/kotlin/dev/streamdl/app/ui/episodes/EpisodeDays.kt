package dev.streamdl.app.ui.episodes

import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.player.releasedAt
import kotlin.time.Instant

// The rules of "New episodes": which episodes are out and which are to come, on which day (the
// device's, not UTC's), and what is worth a place in the short row.

/** The episodes of one day, with the day as it is said: "Today", "Fri 25 Dec". */
data class EpisodeDay(val label: String, val episodes: List<CalendarEpisode>)

/** An episode in the short row. [more]: how many others of the series are out and not watched. */
data class EpisodeCard(val episode: CalendarEpisode, val day: String, val out: Boolean, val more: Int)

/** The device's distance from UTC at a moment, in seconds. */
fun interface UtcOffset {
    fun at(epochSeconds: Long): Int
}

/** Days since 1970 of a moment, on the device's calendar. */
internal fun localDay(at: Instant, offset: UtcOffset): Long = (at.epochSeconds + offset.at(at.epochSeconds)).floorDiv(DAY_SECONDS)

/** Out: not a date of the future. An episode without a readable date is not in a calendar. */
fun CalendarEpisode.isOut(now: Instant): Boolean = releasedAt(released)?.let { it <= now } ?: false

/** "Today", "Yesterday", "Tomorrow", else "Fri 25 Dec", with the year when it is another one. */
internal fun dayLabel(day: Long, today: Long): String = when (day - today) {
    0L -> "Today"
    1L -> "Tomorrow"
    -1L -> "Yesterday"
    else -> {
        val date = civil(day)
        val year = if (date.year != civil(today).year) " ${date.year}" else ""
        // 1970-01-01 was a Thursday.
        "${WEEKDAYS[(day + 3).mod(7)]} ${date.day} ${MONTHS[date.month - 1]}$year"
    }
}

private val NO_TITLE_YET = Regex("""(tba|tbd|to be announced|episode \d+)?""", RegexOption.IGNORE_CASE)

/**
 * Not out: its date is in the future, or it has neither a date nor a real title while others of
 * the series ([all]) have a date.
 */
fun Video.notOutYet(all: List<Video>, now: Instant): Boolean {
    val at = releasedAt(released) ?: return NO_TITLE_YET.matches(title.trim()) && all.any { releasedAt(it.released) != null }
    return at > now
}

/** What the list of episodes says of one: its [day], as it is shown, and that it is [notOut]. */
data class EpisodeDate(val day: String?, val notOut: Boolean)

/** The dates of all episodes of a series, by id: worked out once, not by each row that comes into sight. */
fun episodeDates(videos: List<Video>, now: Instant, offset: UtcOffset): Map<String, EpisodeDate> {
    val times = videos.map { releasedAt(it.released) }
    val dated = times.any { it != null }
    val dates = HashMap<String, EpisodeDate>(videos.size * 2)
    videos.forEachIndexed { i, video ->
        if (video.id in dates) return@forEachIndexed
        val at = times[i]
        val notOut = if (at != null) at > now else dated && NO_TITLE_YET.matches(video.title.trim())
        val day = if (at != null) (if (at > now) "Out " else "") + releaseDay(at, now, offset) else if (notOut) "Not out yet" else null
        dates[video.id] = EpisodeDate(day, notOut)
    }
    return dates
}

/** The day of a moment within a sentence: "Fri 25 Dec", "tomorrow". */
fun releaseDay(at: Instant, now: Instant, offset: UtcOffset): String {
    val day = localDay(at, offset)
    val today = localDay(now, offset)
    return dayLabel(day, today).let { if (day - today in -1L..1L) it.lowercase() else it }
}

/** "26 September 2012". */
internal fun longDate(at: Instant, offset: UtcOffset): String = civil(localDay(at, offset)).let { "${it.day} ${LONG_MONTHS[it.month - 1]} ${it.year}" }

/** By day. [out]: what is out, the newest day first; else what is to come, the next day first. */
fun episodeDays(episodes: List<CalendarEpisode>, out: Boolean, now: Instant, offset: UtcOffset): List<EpisodeDay> {
    val today = localDay(now, offset)
    val days = episodes.filter { releasedAt(it.released) != null && it.isOut(now) == out }
        .groupBy { localDay(releasedAt(it.released)!!, offset) }
        .toList().sortedBy { it.first }
        .map { (day, list) -> EpisodeDay(dayLabel(day, today), list) }
    return if (out) days.asReversed() else days
}

/**
 * The short row: of each series the first episode of the last two weeks that is not watched yet,
 * the newest first, then of each series the next one to come within a month. A season that came
 * out in one go is one card, not ten.
 */
fun episodeCards(episodes: List<CalendarEpisode>, now: Instant, offset: UtcOffset): List<EpisodeCard> {
    val today = localDay(now, offset)
    fun day(e: CalendarEpisode) = localDay(releasedAt(e.released)!!, offset)
    val dated = episodes.filter { releasedAt(it.released) != null && it.season != 0 }.sortedBy { releasedAt(it.released) }
    val (out, coming) = dated.partition { it.isOut(now) }
    val news = out.filter { !it.watched && day(it) > today - ROW_PAST_DAYS }.groupBy { it.metaId }.values
        .sortedByDescending { releasedAt(it.last().released) }
        .map { list -> EpisodeCard(list.first(), dayLabel(day(list.first()), today), out = true, more = list.size - 1) }
    val next = coming.filter { day(it) <= today + ROW_AHEAD_DAYS }.distinctBy { it.metaId }
        .map { EpisodeCard(it, dayLabel(day(it), today), out = false, more = 0) }
    return news + next
}

/**
 * Where a series goes on when nothing of it is in progress: the first episode after the last
 * watched one that is out and not watched. Null: nothing was watched yet, or all of it.
 */
fun nextToWatch(videos: List<Video>, now: Instant): Video? {
    val regular = videos.filter { it.season != 0 }
    val last = regular.indexOfLast { it.watched }
    if (last < 0) return null
    return regular.drop(last + 1).firstOrNull { v -> !v.watched && releasedAt(v.released).let { it == null || it <= now } }
}

private class Civil(val year: Long, val month: Int, val day: Int)

/** The date of a day since 1970 (Howard Hinnant's civil_from_days). */
private fun civil(epochDay: Long): Civil {
    val z = epochDay + 719_468
    val era = z.floorDiv(146_097L)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val month = if (mp < 10) mp + 3 else mp - 9
    return Civil(yoe + era * 400 + if (month <= 2) 1 else 0, month.toInt(), (doy - (153 * mp + 2) / 5 + 1).toInt())
}

private const val DAY_SECONDS = 86_400L
private const val ROW_PAST_DAYS = 14
private const val ROW_AHEAD_DAYS = 31
private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val LONG_MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
