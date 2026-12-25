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
    else -> listOf(
        "Connected to ${status.people} ${if (status.people == 1) "person" else "people"}",
        // Also when it is nothing: that is why the video does not start.
        if (status.speedBps < 1_000) "0\u00A0KB/s" else formatSpeed(status.speedBps),
    ).joinToString(", ")
}

/**
 * The bar until the first picture, out of [TorrentStatus.start]. It never goes back: when the
 * player jumps to where the video was left, what is needed there takes the rest of the bar.
 */
class StartProgress {
    /** The video goes on in the middle: its start is only half of the way. True until it is known. */
    var resumes = true
    private var last = 0f
    private var floor = 0f
    private var shown = 0f

    /** Null: nothing to show yet, people are still being looked for. */
    fun next(status: TorrentStatus?): Float? {
        if (status == null || !status.found) return shown.takeIf { it > 0f }
        val now = status.start.coerceIn(0f, 1f)
        if (now < last - 0.05f) floor = shown
        last = now
        val room = if (resumes && floor == 0f) 0.5f else FULL
        shown = maxOf(shown, floor + (room - floor).coerceAtLeast(0f) * now)
        return shown
    }

    private companion object {
        /** Full is only what plays. */
        const val FULL = 0.97f
    }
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
