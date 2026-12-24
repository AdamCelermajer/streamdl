package dev.streamdl.app.live

import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.unresolved
import dev.streamdl.app.torrents.isTorrentAddress
import kotlinx.coroutines.flow.StateFlow

/** What is being listened to, for the bar and the screen that show it. */
data class ListenState(
    /** What was opened: its title, its picture, its stream. */
    val request: PlayRequest,
    /** It is meant to play (also while it loads); false: paused. */
    val playing: Boolean = true,
    /** Nothing is heard yet, or not at the moment. */
    val loading: Boolean = true,
    /** The stream broke off and is opened anew. */
    val reconnecting: Boolean = false,
    /** No end, no position. False until the player knows. */
    val live: Boolean = false,
    val song: Song? = null,
    val positionMs: Long = 0,
    /** 0: not known, or [live]. */
    val durationMs: Long = 0,
    val speed: Float = 1f,
    /** It cannot be played (any more). */
    val error: String? = null,
)

/** The line under the name of what is listened to: what matters most of it now. */
fun ListenState.line(): String = when {
    error != null -> error
    reconnecting -> "Reconnecting"
    !playing -> "Paused"
    song != null -> song.line
    live -> "Live"
    loading -> "Loading"
    else -> request.subtitle.orEmpty()
}

/** "4:07", "1:02:45" */
fun clockText(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s % 3600 / 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/**
 * Sound that goes on while the app shows something else, or nothing (radio, music, podcasts).
 * Android: a media session service. Main thread.
 */
interface Listening {
    /** Null: nothing is being listened to. */
    val state: StateFlow<ListenState?>

    /** The full screen is wanted: something was just started, or its notification was tapped. */
    val screenRequest: StateFlow<Boolean>
    fun screenShown()

    fun play(request: PlayRequest)
    fun pause()
    fun resume()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)

    /** After an error: opens the stream anew. */
    fun retry()

    /** Ends it: nothing plays, loads or shows after this. */
    fun stop()
}

/**
 * Whether [request] is opened as sound from the start, without the video player. By its type
 * where that can only mean sound; else only when it was played before and had no picture.
 */
fun startsAsSound(request: PlayRequest, seen: SeenAs?): Boolean = when {
    // A torrent is waited for in the video player.
    request.unresolved || isTorrentAddress(request.url) -> false
    Kinds.isSoundOnly(request.kind) -> true
    seen != null -> seen.sound
    else -> Kinds.isForListening(request.kind) && SOUND_FILE.containsMatchIn(request.url.substringBefore('?').substringBefore('#'))
}

private val SOUND_FILE = Regex("""(?i)\.(mp3|m4a|m4b|aac|ogg|oga|opus|flac|wav)$""")

/**
 * The video player opened something without a picture: whether it goes on as sound, where it
 * also plays with the screen off. Not an episode of a series: those go on to the next one,
 * which only the video player does.
 */
fun continuesAsSound(request: PlayRequest, live: Boolean): Boolean = !isTorrentAddress(request.url) && (live || (request.season == null && request.episode == null && request.kind.trim().lowercase() != "series"))
