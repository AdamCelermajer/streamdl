package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.Video
import kotlin.time.Instant

// "Next episode": which episode, which stream, and when. Plain rules, tested on the host
// (NextEpisodeRulesTest); [NextUp] acts on them.

/** The episodes of a title. [complete]: all there are; false: only the downloaded ones are known (no connection). */
data class EpisodeList(val videos: List<Video>, val complete: Boolean = true)

/**
 * The episode after another one.
 * [skips]: episodes in between may be missing from the list (only the downloads are known), so it
 * must not start by itself. [undated]: the addon gives dates, but none for this one, so it may
 * not be out yet: it is only offered by itself when there is a stream for it.
 */
data class NextEpisode(val video: Video, val skips: Boolean = false, val undated: Boolean = false)

/** Titles that are no series: a list of videos there is not something to play one after the other. */
private val NO_SERIES = setOf("movie", "channel", "tv")

private const val SPECIALS = 0

/** The season of a numbered episode. An addon that gives only episode numbers has one season. */
private val Video.seasonOrFirst: Int get() = season ?: 1

/** What an episode is known by when an addon lists it twice: its number and its name. */
private data class EpisodeKey(val season: Int, val episode: Int, val title: String)

/**
 * The episode that comes after the one with [videoId] (or else after [season], [episode]) in
 * [list], or null: there is none, it is not out at [now], or the current one is not in the list.
 *
 * - By season and episode number, whatever order the addon has them in; the first episode of the
 *   next season comes after the last one of a season. Specials (season 0) are not in between, but
 *   after a special comes the next special.
 * - An episode listed twice counts once. Two with the same number and different names are two
 *   parts: both are played.
 * - Episodes without a number are only after one another, by date if all of them have one, else as listed.
 * - An episode that is not out yet ends the row: it is not jumped over to a later one.
 */
fun nextEpisode(list: EpisodeList, kind: String, videoId: String, season: Int?, episode: Int?, now: Instant): NextEpisode? {
    if (kind.lowercase() in NO_SERIES || list.videos.size < 2) return null
    val current = list.videos.firstOrNull { it.id == videoId }
        ?: list.videos.firstOrNull { episode != null && it.episode == episode && it.seasonOrFirst == (season ?: 1) }
        ?: return null
    val next = around(list.videos, current).second.firstOrNull() ?: return null
    val released = releasedAt(next.released)
    if (released != null && released > now) return null
    return NextEpisode(
        video = next,
        skips = !list.complete && !(next.seasonOrFirst == current.seasonOrFirst && isRightAfter(current.episode, next.episode)),
        undated = released == null && list.complete && releasedAt(current.released) != null,
    )
}

private fun isRightAfter(episode: Int?, next: Int?): Boolean = episode != null && next != null && next - episode in 0..1

/** The episode that comes before the one with [videoId], by the same order. Null: there is none, or that one is not in the list. */
fun episodeBefore(list: EpisodeList, videoId: String): Video? =
    list.videos.firstOrNull { it.id == videoId }?.let { around(list.videos, it).first.lastOrNull() }

/** What is watched before [current], and what after it, both in order. */
private fun around(videos: List<Video>, current: Video): Pair<List<Video>, List<Video>> {
    val inOrder = if (current.episode != null) byNumber(videos, current) else byDate(videos, current)
    val at = inOrder.indexOfFirst { if (current.episode != null) keyOf(it) == keyOf(current) else it.id == current.id }
    return inOrder.take(at).filter { it.id != current.id } to inOrder.drop(at + 1).filter { it.id != current.id }
}

private fun keyOf(v: Video) = EpisodeKey(v.seasonOrFirst, v.episode ?: 0, v.title.trim().lowercase())

private fun byNumber(videos: List<Video>, current: Video): List<Video> =
    videos
        .filter { it.episode != null && (it.seasonOrFirst == SPECIALS) == (current.seasonOrFirst == SPECIALS) }
        // Stable: with the same number and date they stay as listed.
        .sortedWith(compareBy({ it.seasonOrFirst }, { it.episode }, { it.released ?: LATE }))
        .distinctBy(::keyOf)

private fun byDate(videos: List<Video>, current: Video): List<Video> {
    val others = videos.filter { it.episode == null && (it.season == SPECIALS) == (current.season == SPECIALS) }.distinctBy { it.id }
    return if (others.all { releasedAt(it.released) != null }) others.sortedBy { releasedAt(it.released) } else others
}

/** Sorts after every date. */
private const val LATE = "~"

/** An addon's date: "2011-05-01T00:00:00Z", with or without the time. Null: none, or not a date. */
internal fun releasedAt(text: String?): Instant? {
    val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return Instant.parseOrNull(value) ?: Instant.parseOrNull(value.take(10) + "T00:00:00Z")
}

/**
 * The stream to go on with, out of what the addons have for the next episode: from the same addon
 * and in the same `bingeGroup` as [current], the stream that plays now. That is how addons say
 * "the same source and quality". Of several, one from the same torrent (a whole season in one),
 * else the first. Null: none; the user chooses.
 */
fun pickNextStream(streams: List<StreamItem>, current: StreamItem): StreamItem? {
    val group = current.bingeGroup?.takeIf { it.isNotBlank() } ?: return null
    val same = streams.filter { it.addonUrl == current.addonUrl && it.bingeGroup == group && it.playable && !isSameFile(it.source, current.source) }
    val torrent = (current.source as? StreamSource.Torrent)?.infoHash
    return same.firstOrNull { torrent != null && (it.source as? StreamSource.Torrent)?.infoHash == torrent } ?: same.firstOrNull()
}

/** The very file that plays now: an addon that does not know the episode's file in a season's torrent, or that ignores the number. */
private fun isSameFile(a: StreamSource, b: StreamSource): Boolean = when {
    a is StreamSource.Url && b is StreamSource.Url -> a.url == b.url
    a is StreamSource.Torrent && b is StreamSource.Torrent -> a.infoHash == b.infoHash && a.fileIdx == b.fileIdx
    else -> false
}

/** A chapter of the video file. */
data class Chapter(val startMs: Long, val title: String?)

/** The whole title of a chapter with the closing credits: "Credits", "End Credits", "ED", "Ending", "Outro 2". Not "Post-credits scene", not "Happy ending". */
private val CREDITS = Regex("(the )?((end|ending|closing|final) )?credits?( roll)?|(ending|closing)( theme| song)?|end titles?|outro|ed")
private val PREVIEW = Regex("""\b(preview|next|trailer|teaser|coming up)\b""", RegexOption.IGNORE_CASE)

/** Without "Chapter 6:", "06 - " before it and a number after it. */
private fun chapterName(title: String?): String = title.orEmpty().lowercase()
    .replace(Regex("^chapter\\b"), "")
    .trim { !it.isLetter() }

/** Credits that start before this share of the video are not the ones at its end. */
private const val CREDITS_FROM = 0.66

/**
 * Where the closing credits start, if the file's chapters name them ("Credits", "Ending", "Outro",
 * "ED"); null: not known. When another scene comes after them (not just a preview of the next
 * episode) they do not count: it would be cut off.
 */
fun creditsStart(chapters: List<Chapter>, durationMs: Long): Long? {
    if (durationMs <= 0) return null
    val inOrder = chapters.sortedBy { it.startMs }
    val at = inOrder.indexOfLast { CREDITS.matches(chapterName(it.title)) }
    val credits = inOrder.getOrNull(at) ?: return null
    if (credits.startMs < durationMs * CREDITS_FROM || credits.startMs >= durationMs) return null
    val after = inOrder.drop(at + 1).filter { it.startMs in (credits.startMs + 1) until durationMs - AFTER_CREDITS_MS }
    return credits.startMs.takeIf { after.all { PREVIEW.containsMatchIn(it.title.orEmpty()) } }
}

/** A last chapter shorter than this is only the end mark some files have. */
private const val AFTER_CREDITS_MS = 2_000L

/**
 * The names a chapter with the opening titles can have, the clearest first: "OP", "Opening Credits",
 * "Main Title"; "Opening", which can also be the first scene; "Intro", which beside one of the
 * others is the scene before them.
 */
private val OPENINGS = listOf(
    Regex("(the )?(opening|title|main title|intro) (credits?|titles?|theme|song|sequence)|(main|opening) titles?|title sequence|theme( song)?|(nc)?op( ?\\d+)?( ?[-:(].*)?"),
    Regex("(the )?opening"),
    Regex("(the )?intro"),
)

/** "Op. 27" is a piece of music. */
private val OPUS = Regex("""\bop\. ?\d""", RegexOption.IGNORE_CASE)

/** Opening titles are this long; anything else with their name is a scene, or a mistake. */
private val OPENING_LENGTH_MS = 5_000L..240_000L

/**
 * The opening titles, if the file's chapters name them: from the start of that chapter until the
 * next one begins. Null: not known, or not certain enough to jump over it.
 */
fun introOf(chapters: List<Chapter>, durationMs: Long): LongRange? {
    if (durationMs <= 0) return null
    val inOrder = chapters.sortedBy { it.startMs }.filterNot { OPUS.containsMatchIn(it.title.orEmpty()) }
    val opening = OPENINGS.firstNotNullOfOrNull { name -> inOrder.firstOrNull { name.matches(chapterName(it.title)) } } ?: return null
    val end = inOrder.firstOrNull { it.startMs > opening.startMs }?.startMs ?: return null
    if (opening.startMs >= durationMs / 2 || end >= durationMs || end - opening.startMs !in OPENING_LENGTH_MS) return null
    return opening.startMs until end
}

/**
 * When the next episode is offered and when it starts by itself, as positions in the video.
 * [playAtMs]: null = at its end.
 */
data class NextUpTiming(val showAtMs: Long, val playAtMs: Long?)

/** With known credits: the next episode starts this long after them. */
const val CREDITS_COUNTDOWN_MS = 10_000L

/** Without: offered in the last fiftieth of the video, but within these limits. */
private const val SHARE_OF_LENGTH = 50
private const val MIN_OFFER_MS = 15_000L
private const val MAX_OFFER_MS = 45_000L

/**
 * [creditsAtMs] known: offered when they start, and played soon after. Not known: offered shortly
 * before the end (15 to 45 s, by the length; never more than the last third of a short clip) and
 * played at the end, so nothing of the episode is lost. Null: the length is not known.
 */
fun nextUpTiming(durationMs: Long, creditsAtMs: Long?): NextUpTiming? {
    if (durationMs <= 0) return null
    if (creditsAtMs != null && creditsAtMs in 1 until durationMs) {
        return NextUpTiming(creditsAtMs, (creditsAtMs + CREDITS_COUNTDOWN_MS).takeIf { it < durationMs })
    }
    val before = minOf((durationMs / SHARE_OF_LENGTH).coerceIn(MIN_OFFER_MS, MAX_OFFER_MS), durationMs / 3)
    return NextUpTiming(durationMs - before, null)
}

/** The countdown's number: whole seconds until [playAtMs] at this [speed], at least 1 while there is something left. */
fun secondsLeft(positionMs: Long, playAtMs: Long, speed: Float): Int {
    val left = (playAtMs - positionMs).coerceAtLeast(0) / (if (speed > 0f) speed else 1f)
    return ((left + 999) / 1000).toInt()
}

/**
 * Whether anybody is still watching: asked before the next episode starts by itself after
 * [limit] that did, one after the other, without a touch in between.
 */
class StillWatching(private val limit: Int = 4) {
    private var inARow = 0

    val mustAsk: Boolean get() = inARow >= limit

    /** The screen, a headset button or anything else of the player was used. */
    fun touched() {
        inARow = 0
    }

    fun startedByItself() {
        inARow++
    }
}
