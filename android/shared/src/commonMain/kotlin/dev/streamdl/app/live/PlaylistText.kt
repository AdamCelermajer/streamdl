package dev.streamdl.app.live

/** What an address that looked like a file turned out to be, by its first lines. */
sealed interface OpenedAs {
    /** An HLS playlist. */
    data object Hls : OpenedAs

    /** A DASH manifest. */
    data object Dash : OpenedAs

    /** A small text that names the real address (the .m3u and .pls files of radio stations). */
    data class Link(val url: String) : OpenedAs
}

/** Enough of the beginning to tell. */
const val PLAYLIST_TEXT_BYTES = 16 * 1024

private val PLS_FILE = Regex("""(?im)^\s*file\d*\s*=\s*(\S+)""")
private val ASX_REF = Regex("""(?i)<ref\s+href\s*=\s*["']([^"']+)""")

/**
 * Playlists are known by their ending or by what their server says; behind a redirect or with a
 * wrong content type they are known by neither, and the player takes them for a broken video.
 * [text]: the beginning of what the address sent. Null: no playlist.
 */
fun openedAs(text: String): OpenedAs? {
    val start = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
    val head = start.take(200).lowercase()
    return when {
        head.startsWith("#extm3u") && ("#EXT-X-" in start) -> OpenedAs.Hls
        head.startsWith("#extm3u") || isWebAddress(head) -> start.lineSequence().map { it.trim() }.firstOrNull { isWebAddress(it) }?.let(OpenedAs::Link)
        head.startsWith("[playlist]") -> PLS_FILE.find(start)?.groupValues?.get(1)?.takeIf(::isWebAddress)?.let(OpenedAs::Link)
        head.startsWith("<asx") -> ASX_REF.find(start)?.groupValues?.get(1)?.takeIf(::isWebAddress)?.let(OpenedAs::Link)
        head.startsWith("<mpd") || (head.startsWith("<?xml") && "<MPD" in start) -> OpenedAs.Dash
        else -> null
    }
}

private fun isWebAddress(text: String): Boolean = text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)
