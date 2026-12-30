package dev.streamdl.app.player

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

// The player's rules that need nothing of Android: plain Kotlin, tested on the host
// (src/test, `./gradlew :app:testDebugUnitTest -PskipRust`).

/**
 * Whether an addon's request headers (they can hold its credentials: Authorization, Cookie, a
 * token) go along with a request. `first*`: the stream's own link, as the addon gave it; the
 * others: the address a request of the player goes to, which is another one after a redirect,
 * and for the segments of an HLS or DASH stream whatever its playlist names.
 *
 * Only the server of the stream's link gets them, as in the download engine (`same_server` in
 * rust/fastdl/src/engine.rs): the same host, scheme and port. One exception: the same host
 * sending http on to https, each on its usual port. Never another host, and never from https to
 * http, where they would cross the network unprotected.
 */
fun addonHeadersGoTo(
    firstScheme: String,
    firstHost: String,
    firstPort: Int,
    scheme: String,
    host: String,
    port: Int,
): Boolean {
    if (!host.equals(firstHost, ignoreCase = true)) return false
    if (scheme.equals(firstScheme, ignoreCase = true)) return port == firstPort
    return firstScheme.equals("http", ignoreCase = true) && scheme.equals("https", ignoreCase = true) &&
        firstPort == 80 && port == 443
}

/** Headers that hold no secret; many a server wants them with every request. */
private val HARMLESS_HEADERS = setOf("user-agent", "referer", "origin", "accept", "accept-language", "accept-encoding")

/** Whether a header of an addon can be a credential: Cookie, Authorization, one of its own. */
fun isSecretHeader(name: String): Boolean = name.lowercase() !in HARMLESS_HEADERS

/** What the HLS playlist [text] links to: segments, keys, other playlists. */
fun playlistLinks(text: String): List<String> = text.lines().map { it.trim() }.flatMap { line ->
    if (line.startsWith("#")) PLAYLIST_URI.findAll(line).map { it.groupValues[1] }.toList() else listOf(line)
}.filter { it.isNotEmpty() }

private val PLAYLIST_URI = Regex("URI=\"([^\"]*)\"")

/** A placeholder clip is smaller than this (the same rule as the download queue's, `downloads/queue.rs`). */
private const val PLACEHOLDER_MAX_BYTES = 40L * 1024 * 1024

private val PLACEHOLDER_CLIPS = listOf(
    "downloading", "download_failed", "failed_download", "failed_access", "failed_rar", "failed_opening",
    "failed_unexpected", "failed_infringement", "limits_exceeded", "blocked_access", "torrent_not_downloaded",
    "transfer_error",
)

/**
 * Some addons answer with a short clip ("your file is being downloaded", "download failed")
 * when the real file is not ready. It is a valid video, so it would play, and its end would
 * count as the end of the film. [name]: the file name the link led to; [length]: the size of
 * the whole file; [expected]: the size the addon named for the stream, if any.
 *
 * Only for a video that is one file, asked for whole: see [mayBePlaceholderClip].
 */
fun isPlaceholderClip(name: String, length: Long, expected: Long?): Boolean {
    if (length <= 0 || length >= PLACEHOLDER_MAX_BYTES) return false
    // Far smaller than the addon said (a real size is never off by half).
    if (expected != null && expected >= 2 * PLACEHOLDER_MAX_BYTES && length < expected / 2) return true
    // The clips' own names (some addons: downloading_v2.mp4, failed_download_v2.mp4, ...).
    val stem = name.lowercase().substringBeforeLast('.')
    return PLACEHOLDER_CLIPS.any { stem == it || stem.startsWith(it + "_v") }
}

/**
 * Whether what the player has just opened can be judged by [isPlaceholderClip] at all: the
 * length it got must be the size of the whole video. That is so only for
 * - the video's own link ([mainUri]), not a subtitle file, a segment or a key;
 * - asked from its first byte ([position] 0) to its end ([unbounded]: no length was asked for.
 *   With one, the answer's length is the length asked for);
 * - a video in one file ([progressive]). An HLS or DASH stream is a small playlist and many
 *   small segments: none of them says anything about the size of the film.
 */
fun mayBePlaceholderClip(mainUri: Boolean, position: Long, unbounded: Boolean, progressive: Boolean): Boolean =
    mainUri && position == 0L && unbounded && progressive

/** True for a link or a content type of an HLS, DASH or SmoothStreaming manifest (not one video file). */
fun isManifest(path: String, contentType: String?): Boolean {
    val lowerPath = path.lowercase()
    if (MANIFEST_ENDINGS.any { lowerPath.endsWith(it) } || MANIFEST_FOLDER.containsMatchIn(lowerPath)) return true
    val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return type in MANIFEST_TYPES
}

private val MANIFEST_ENDINGS = listOf(".m3u8", ".m3u", ".mpd", ".ism", ".isml")
private val MANIFEST_FOLDER = Regex("\\.isml?/manifest")
private val MANIFEST_TYPES = setOf(
    "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
    "application/dash+xml", "application/vnd.ms-sstr+xml",
)

/** An end this close to the known length is the end of the video (credits cut off, padding). */
private const val END_TOLERANCE_MS = 30_000L

/** ... and for a short video a tenth of its length, but at least this. */
private const val MIN_END_TOLERANCE_MS = 2_000L

/** A failure this close to the end is taken as the end. */
private const val FAILED_NEAR_END_MS = 5_000L

/** An end this close to the length of the video counts as its end. */
fun endTolerance(durationMs: Long): Long = minOf(END_TOLERANCE_MS, maxOf(MIN_END_TOLERANCE_MS, durationMs / 10))

/**
 * A playback error in the last seconds of a video that was playing: the video is over, there
 * is nothing to show a message for. Not at position 0, and for a short clip "the last seconds"
 * are measured by its length ([endTolerance]): a 4 s clip that fails at its start has not ended.
 */
fun failedAtTheEnd(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && positionMs > 0 && positionMs >= durationMs - minOf(FAILED_NEAR_END_MS, endTolerance(durationMs))

/**
 * Which device decoders are left out, and for which videos.
 *
 * A device decoder that failed on a video before its first picture, on a video that then played
 * with another decoder, is "blamed" for that video ([blame]). One odd file (10-bit H.264, a
 * damaged stream) says little about the decoder, so it is left out
 * - for that video, also when it is opened again;
 * - for every video only once it was blamed for [VIDEOS_FOR_A_BAN] different videos, or at once
 *   if it is one of the emulator's decoders, which fail on every file ([ALWAYS_FAULTY]).
 *
 * Kept until the process ends. Video keys are not logged.
 */
class DecoderBans {
    private val blamed = HashMap<String, MutableSet<String>>()
    private val lock = SynchronizedObject()

    fun blame(decoder: String, video: String) = synchronized(lock) {
        blamed.getOrPut(decoder) { HashSet() } += video
    }

    /** The decoders that are not offered to [video]. */
    fun leftOutFor(video: String): Set<String> = synchronized(lock) {
        blamed.filter { (decoder, videos) ->
            video in videos || videos.size >= VIDEOS_FOR_A_BAN || ALWAYS_FAULTY.any { decoder.startsWith(it) }
        }.keys.toSet()
    }

    companion object {
        const val VIDEOS_FOR_A_BAN = 2

        /** The Android emulator's hardware decoders ("c2.goldfish.h264.decoder", ...). */
        private val ALWAYS_FAULTY = listOf("c2.goldfish.")
    }
}

/** One subtitle track of the video, as the subtitle menu sees it. */
class SubtitleTrackInfo(
    /** The language's code, normalized ("en", "pt-br"); null or "und" if not known. */
    val language: String?,
    /** The language's name to show ("English"); null if not known. */
    val languageName: String?,
    /** The track's own name: from the file ("English SDH", "Commentary"), or an addon's label. */
    val label: String?,
    /** The subtitle addon the file comes from; null for a track inside the video. */
    val addon: String?,
    val kind: SubtitleKind? = null,
    /** "SRT", "PGS": how it is written down. Null where that is not known. */
    val format: String? = null,
)

/** A line of the subtitle menu: [index] is the track's place in the list given to [subtitleMenu]. */
data class SubtitleMenuLine(val index: Int, val title: String, val detail: String)

/**
 * The subtitle menu's lines, in their order.
 *
 * - Title: the language's name (the label, if the language is not known). Detail: where the
 *   track comes from: "In the video", or the addon's name; with the track's own label, if any.
 *   Tracks that would still read the same get "1 of 2", "2 of 2" (two files of one addon).
 * - Order: the languages of [preferred] first (the language chosen last, then the device's,
 *   then English), in that order; then the other languages by name; tracks with no language
 *   last. In one language: the tracks inside the video, then the addons' files in their order.
 */
fun subtitleMenu(tracks: List<SubtitleTrackInfo>, preferred: List<String>): List<SubtitleMenuLine> {
    fun base(code: String?): String? = code?.lowercase()?.takeIf { it.isNotBlank() && it != "und" }
    val wanted = preferred.mapNotNull { base(it) }
    fun rank(code: String?): Int {
        val c = base(code) ?: return Int.MAX_VALUE
        // An exact match first ("pt-br"), else the same language without the region ("pt").
        val exact = wanted.indexOf(c)
        if (exact >= 0) return exact
        val primary = wanted.indexOfFirst { it.substringBefore('-') == c.substringBefore('-') }
        return if (primary >= 0) primary else Int.MAX_VALUE - 1
    }
    val lines = tracks.mapIndexed { index, track ->
        val title = track.languageName?.takeIf { it.isNotBlank() } ?: track.label?.takeIf { it.isNotBlank() } ?: "Unknown language"
        val own = track.label?.trim()?.takeIf { it.isNotEmpty() && !it.equals(title, ignoreCase = true) && it != track.addon }
        val source = track.addon?.takeIf { it.isNotBlank() } ?: "In the video"
        SubtitleMenuLine(index, title, listOfNotNull(own, source).joinToString(" · "))
    }
    val ordered = lines.sortedWith(
        compareBy<SubtitleMenuLine>(
            { rank(tracks[it.index].language) },
            // Languages that are not preferred: by name, a track with no language at the end.
            { if (rank(tracks[it.index].language) >= Int.MAX_VALUE - 1) it.title.lowercase() else "" },
            { if (tracks[it.index].addon == null) 0 else 1 },
            { it.index },
        ),
    )
    val counts = ordered.groupingBy { it.title to it.detail }.eachCount()
    val seen = HashMap<Pair<String, String>, Int>()
    return ordered.map { line ->
        val key = line.title to line.detail
        val total = counts[key] ?: 1
        if (total < 2) {
            line
        } else {
            val n = (seen[key] ?: 0) + 1
            seen[key] = n
            line.copy(detail = "${line.detail} · $n of $total")
        }
    }
}

/**
 * How much of a stream that was already played is kept in memory, in ms, so that "10 s back"
 * shows its picture at once instead of asking the server again. 0: nothing.
 *
 * It shares the player's buffer with what is still to come: kept for a very large file, it
 * would leave too little of that and the video would stop to load. So it depends on how many
 * bytes a second the file has at most: its [sizeBytes] (as the addon says) over a short running
 * time for its kind. Where the size is not known, [text] (the addon's description) must name a
 * format that is small, and none that is always large.
 */
fun backBufferMs(sizeBytes: Long?, movie: Boolean, text: String): Int {
    val fits = if (sizeBytes != null && sizeBytes > 0) {
        sizeBytes / (if (movie) SHORT_MOVIE_SECS else SHORT_EPISODE_SECS) * (BACK_BUFFER_MS / 1000) <= BACK_BUFFER_MAX_BYTES
    } else {
        SMALL_FORMAT.containsMatchIn(text) && !LARGE_FORMAT.containsMatchIn(text)
    }
    return if (fits) BACK_BUFFER_MS else 0
}

/** The 10 s step, and what is played between two taps. */
private const val BACK_BUFFER_MS = 15_000

/** A third of the player's buffer. */
const val BACK_BUFFER_MAX_BYTES = 48_000_000L
private const val SHORT_MOVIE_SECS = 75 * 60L
private const val SHORT_EPISODE_SECS = 20 * 60L
private val SMALL_FORMAT = Regex("\\b(480|576|720|1080)p", RegexOption.IGNORE_CASE)
private val LARGE_FORMAT = Regex("2160p|\\b4k\\b|\\buhd\\b|remux", RegexOption.IGNORE_CASE)

/**
 * Is one of the subtitle files ([files], language codes) in a language the user prefers ([preferred], best first) to
 * the one shown now ([shown]; null: none is shown)?
 */
fun lateSubtitlesHelp(shown: String?, files: List<String?>, preferred: List<String>): Boolean {
    val best = bestSubtitle(files, preferred) ?: return false
    return rank(files[best], preferred) < rank(shown, preferred)
}

/** Which of the [files] is in the language the user prefers most: the first of them. Null: there is none. */
fun bestSubtitle(files: List<String?>, preferred: List<String>): Int? = files.indices.minByOrNull { rank(files[it], preferred) }

private fun rank(code: String?, preferred: List<String>): Int {
    val language = code?.lowercase()?.substringBefore('-') ?: return Int.MAX_VALUE
    return preferred.indexOfFirst { it.lowercase().substringBefore('-') == language }.let { if (it < 0) Int.MAX_VALUE else it }
}

/**
 * How many bytes of a video the player loads ahead, on a device with [memory] in all, of which the
 * app may use [heap]. The film shares the heap with the app itself: a box with 1 GB gives it less
 * than a 4K film would like to have, and an app that wants more is ended by the system.
 */
fun playerBufferBytes(heap: Long, memory: Long): Int =
    minOf(heap - 56 * MIB, memory / 16, 160 * MIB).coerceAtLeast(24 * MIB).toInt()

/**
 * How many bytes of a film the core keeps for the player, outside the heap (FilmReader): at most an eighth of the device's
 * [memory], and a third of what is [free] now. The rest is for the pictures, which take as much, and for the system. A 32-bit
 * app has no more than 4 GB of addresses for all it does, however much memory there is.
 */
fun filmRoomBytes(memory: Long, free: Long, is64Bit: Boolean = true): Long =
    minOf(memory / 8, free / 3, if (is64Bit) 512 * MIB else 256 * MIB).coerceAtLeast(32 * MIB)

/**
 * How a film of [length] bytes and [secs] seconds uses the [room] it has: what is loaded ahead, and what was read and is kept.
 * Ahead is at most what plays in a few minutes: who stops watching has not paid for the rest. What is kept is enough to go 10 s
 * back from the picture, which is behind what the player has read ([FILM_PLAYER_BYTES]); where that is too much, a quarter.
 * 0 seconds: not known yet.
 */
fun filmRoom(room: Long, length: Long, secs: Double): Pair<Long, Long> {
    if (secs <= 0 || length <= 0) return room - room / 4 to room / 4
    val rate = length / secs
    val back = FILM_PLAYER_BYTES + (rate * BACK_BUFFER_MS / 1000).toLong()
    val behind = if (back <= room / 2) back else room / 4
    return minOf(room - behind, (rate * FILM_AHEAD_SECS).toLong().coerceAtLeast(24 * MIB)) to behind
}

/** What the player itself holds of a film that the core reads: 2 s of the largest. What comes after that lies ready in the core. */
const val FILM_PLAYER_BYTES = 16L * 1024 * 1024
private const val FILM_AHEAD_SECS = 180

/** Under this the buffer has no room for what was played, or for languages nobody listens to. */
const val LITTLE_BUFFER = 96 * 1024 * 1024
private const val MIB = 1024 * 1024L
