package dev.streamdl.app.torrents

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Watching a torrent the app fetches itself: the player gets an address on this device
// (rust/bridge/src/torrents/server.rs), and the video arrives from other people meanwhile.

private val TORRENT_ADDRESS = Regex("http://127\\.0\\.0\\.1:\\d+/[0-9a-f]{32}/\\d+/video\\.\\w+")

/** The core's own address of a torrent's video, not a link of an addon. */
fun isTorrentAddress(url: String): Boolean = TORRENT_ADDRESS.matches(url)

/** What is said while such a video loads: the people, and on a line of its own how much is there. */
fun torrentStatusText(status: TorrentStatus?): String =
    listOfNotNull(peopleText(status), status?.takeIf { it.loaded > 0 && it.size > 0 }?.let { "${formatBytes(it.loaded)} of ${formatBytes(it.size)} loaded" })
        .joinToString("\n")

private fun peopleText(status: TorrentStatus?): String = when {
    status == null || (!status.found && status.people == 0) -> "Looking for seeders"
    status.people == 0 -> "Waiting for seeders"
    else -> listOfNotNull(
        "Connected to ${status.people} ${if (status.people == 1) "person" else "people"}",
        status.speedBps.takeIf { it >= 1_000 }?.let(::formatSpeed),
    ).joinToString(", ")
}

/** How fetching [stream] goes now. A failure to ask is null, as when nothing is known. */
suspend fun askTorrentStatus(core: StreamCore, stream: StreamItem): TorrentStatus? =
    try {
        withContext(ioDispatcher) { core.torrentStatus(stream) }
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        null
    }

/**
 * The player's message when such a video stops arriving. [started]: it had been playing.
 * [whyNot]: why torrents cannot be used now ([TorrentGate.whyNot]): they were turned off meanwhile.
 */
fun torrentErrorMessage(started: Boolean, whyNot: String? = Torrents.gate.whyNot): String =
    if (whyNot != null) {
        if (started) "Playback stopped: torrents are off." else "$whyNot."
    } else if (started) {
        "Playback stopped: nobody is sharing this video right now."
    } else {
        "Nobody is sharing this video right now. Pick a stream with more seeders."
    }

/**
 * The player is done with [url], or never got it: the core stops fetching. [finished]: watched
 * to the end, what was fetched is deleted now and not a day later. Nothing is done for other links.
 */
fun releaseTorrent(url: String, finished: Boolean = false) {
    if (!isTorrentAddress(url)) return
    // Not a screen's scope: it is called while the screen goes away.
    CoroutineScope(ioDispatcher).launch { runCatching { CoreProvider.await().releaseStream(url, finished) } }
}
