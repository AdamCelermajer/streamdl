package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.startsAsSound
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.torrents.releaseTorrent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the player needs to play one video and report its progress (docs/CONTRACT.md, section 4). */
data class PlayRequest(
    /** An http(s) URL or an absolute file path. Empty: the player gets it from [stream] ([unresolved]). */
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** "Show name" / "Movie name". */
    val title: String,
    /** "S01E03 - Episode title". */
    val subtitle: String? = null,
    val kind: String,
    val metaId: String,
    val videoId: String,
    val poster: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /**
     * The stream [url] was resolved from; null for a downloaded file. Once the file is loaded
     * the player notes it as this video's last stream (`rememberStream`): a link that does not
     * open never replaces a good one. "Try again" on the player's error screen resolves it anew.
     * It stays in this process (it is not written into the intent).
     */
    val stream: StreamItem? = null,
    /**
     * Started with one click where the title's streams are not in sight: when it does not start, no error is
     * shown, but the title's page with the streams of this video ([PlayerLauncher.otherStreamsRequest]).
     */
    val orStreams: Boolean = false,
) {
    /** The URL and the headers can be signed links / credentials: never print them. */
    override fun toString(): String = "PlayRequest(title=$title, kind=$kind, metaId=$metaId, videoId=$videoId)"
}

/** The screens call it, the platform implements it ([dev.streamdl.app.platform.AppPlatform.play]). */
object PlayerLauncher {
    private var lastLaunchAt = Long.MIN_VALUE / 2

    private val otherStreams = MutableStateFlow<PlayRequest?>(null)

    /**
     * Set when the player was closed with "Other streams" on its error screen: the video the
     * user wants another stream for (`metaId`, `videoId`, `title`, ...). The ui opens its streams
     * sheet for it and calls [otherStreamsShown]. Null otherwise.
     */
    val otherStreamsRequest: StateFlow<PlayRequest?> = otherStreams.asStateFlow()

    /** The ui has opened the streams sheet for [otherStreamsRequest] (or has no place for it). */
    fun otherStreamsShown() {
        otherStreams.value = null
    }

    /** The player's "Other streams": the ui opens the streams sheet for [request]. */
    fun requestOtherStreams(request: PlayRequest) {
        otherStreams.value = request
    }

    /** Opens the full-screen player. */
    fun play(request: PlayRequest) {
        // A double tap must not open two players (the first is not known to the platform yet).
        val now = monotonicMillis()
        if (now - lastLaunchAt < 800) {
            releaseTorrent(request.url)
            return
        }
        lastLaunchAt = now
        // A new video was chosen: an older wish for "other streams" is over.
        otherStreams.value = null
        val listening = Platform.current.listening
        if (listening != null && startsAsSound(request, LiveTitles.shared.of(request.metaId))) HomeNetwork.before(request.url) { listening.play(request) }
        else Platform.current.play(request)
    }
}

/** RFC 7230 `token`: the only characters a header name may have. */
private val HEADER_NAME = Regex("[!#\$%&'*+.^_`|~0-9A-Za-z-]+")
private const val MAX_HEADER_NAME = 128
private const val MAX_HEADER_VALUE = 8192

/**
 * The request headers an addon asked for, made safe to hand to the player. They come from the
 * addon's answer, so they are untrusted: a name that is not a plain token is dropped, and line
 * breaks, NUL and other control characters are taken out of the values. Without this a value
 * with a line break in it would add request headers (or a second request) of the addon's choice.
 */
fun sanitizeHeaders(headers: Map<String, String>): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>(headers.size)
    for ((rawName, rawValue) in headers) {
        val name = rawName.trim()
        if (name.length > MAX_HEADER_NAME || !HEADER_NAME.matches(name)) continue
        val value = rawValue.filter { it == '\t' || (it >= ' ' && it != '\u007f') }.trim()
        if (value.isEmpty() || value.length > MAX_HEADER_VALUE) continue
        out += name to value
    }
    return out
}
