package dev.streamdl.app

/**
 * What this release shows of what is built. The rule for the first public version: few things, and
 * each of them whole. What is off here works in the code and in its tests, and comes back by
 * changing its line.
 */
object Offered {
    /** Torrents can be kept to Wi-Fi, and are asked about on mobile data. Off: they are treated like every other stream. */
    const val wifiOnlyTorrents = false

    /** "Open in another app" for streams (downloaded files have it): VLC does not say that a video was watched to its end. */
    const val otherPlayers = false
}
