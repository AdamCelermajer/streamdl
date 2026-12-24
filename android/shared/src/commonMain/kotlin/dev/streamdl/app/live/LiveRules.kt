package dev.streamdl.app.live

// What is live, and how a live stream is kept going. Plain rules, no player: see LiveRulesTest.

/** What the player knows of the stream once it is open. */
data class LiveSigns(
    /** It has no end: a live HLS or DASH playlist, or an address that just goes on. */
    val endless: Boolean,
    /** It is a playlist (HLS, DASH), not one file or one connection. */
    val playlist: Boolean = false,
    /**
     * The playlist has everything since its start and only grows (HLS type EVENT, or still at its
     * first piece). A server that converts a film while it is watched sends the same.
     */
    val growing: Boolean = false,
    /** Sound, and no picture. */
    val audioOnly: Boolean = false,
    /** The server is a radio server: it sends the names of the songs between the sound (ICY). */
    val station: Boolean = false,
)

/**
 * Whether a stream is live: no position to resume at, no "watched", nothing to download. The
 * player's word decides. The title's type ([kind]) only settles what the player cannot tell: a
 * film whose length its server does not name is no channel, and neither is one that is still
 * being converted. (A radio station is live whatever it is called.)
 */
fun isLive(kind: String, signs: LiveSigns): Boolean = when {
    signs.station -> true
    !signs.endless -> false
    !Kinds.isFilm(kind) -> true
    signs.playlist -> !signs.growing
    else -> signs.audioOnly
}

/** A live stream that can be wound back at least this far has a seek bar; less is only its buffer. */
const val LIVE_WINDOW_MS = 90_000L

/** Further behind the broadcast than this, "Go live" is offered. */
const val BEHIND_LIVE_MS = 20_000L

/** Whether a live stream gets a seek bar: [windowMs] is what the player can go back to now. */
fun hasLiveWindow(seekable: Boolean, windowMs: Long): Boolean = seekable && windowMs >= LIVE_WINDOW_MS

/**
 * A station's connection was paused for this long: what is in memory is over by now, so it is
 * opened anew. (A playlist goes on where it was paused, as long as the server still has that.)
 */
fun isStaleAfterPause(playlist: Boolean, pausedMs: Long): Boolean = !playlist && pausedMs >= 5_000L

/** A live stream that loads without getting anywhere for this long is opened anew. */
const val STALLED_MS = 15_000L

/** Played this long after it was opened anew, it counts as back. */
private const val STEADY_MS = 10_000L

/**
 * How long, and how often, a live stream that broke off is opened anew by itself: at once, then
 * at growing distances, for [giveUpMs]. Times are on any clock that only goes forward.
 */
class Reconnects(private val giveUpMs: Long) {
    private var since: Long? = null
    private var tries = 0
    private var playingSince: Long? = null

    /** Trying: from the moment the stream broke off until it is back for good. */
    val active: Boolean get() = since != null

    /** The stream broke off. How long to wait before it is opened anew; null: it stays away. */
    fun next(now: Long): Long? {
        settle(now)
        playingSince = null
        val first = since ?: now.also { since = it }
        if (now - first >= giveUpMs) return null
        return WAITS.getOrElse(tries++) { WAITS.last() }
    }

    /** It plays. */
    fun playing(now: Long) {
        if (playingSince == null) playingSince = now
    }

    /** It has been back for a while: the next break is a new one. */
    fun settle(now: Long) {
        val from = playingSince ?: return
        if (now - from >= STEADY_MS) reset()
    }

    fun reset() {
        since = null
        tries = 0
        playingSince = null
    }

    private companion object {
        val WAITS = listOf(300L, 1_000L, 2_000L, 4_000L, 8_000L)
    }
}

/** What is on now, as its station says it. */
data class Song(val title: String, val artist: String?) {
    /** "Artist - Title" */
    val line: String get() = if (artist == null) title else "$artist - $title"
}

private val SPOT_TITLE = Regex("""\btext="([^"]*)"""")

/**
 * The song out of a station's title line ("Artist - Title"). Null for what is none: nothing,
 * the station's own name, an address.
 */
fun songOf(line: String?, station: String?): Song? {
    val raw = line?.trim().orEmpty()
    // Some American stations: `Artist - text="Title" song_spot="M" MediaBaseId="0" ...`
    val spot = SPOT_TITLE.find(raw)
    val text = (if (spot != null) raw.substring(0, spot.range.first) + spot.groupValues[1] else raw)
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .trim().trim('-', '~', '|').trim()
    if (text.none { it.isLetterOrDigit() } || text.startsWith("http://") || text.startsWith("https://")) return null
    val name = station?.trim().orEmpty()
    if (name.isNotEmpty() && text.equals(name, ignoreCase = true)) return null
    val parts = text.split(" - ", limit = 2).map { it.trim() }
    return if (parts.size == 2 && parts.none { it.isEmpty() }) Song(title = parts[1], artist = parts[0]) else Song(text, null)
}
