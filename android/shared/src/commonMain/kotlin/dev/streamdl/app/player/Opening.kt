package dev.streamdl.app.player

import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.torrents.releaseTorrent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

// A torrent takes a while before there is something to play: people who share it are looked for.
// That wait is the player's: it opens at once and says how it goes.

/** The player opens for [stream] at once and gets the link itself. Other streams have theirs already. */
fun opensAtOnce(stream: StreamItem): Boolean = Torrents.gate.fetches(stream)

/** The link of [PlayRequest.stream] is not there yet. */
val PlayRequest.unresolved: Boolean get() = url.isEmpty() && stream != null

/** The link of [stream]. For a torrent this takes until the first bytes are there (`torrentStatus` says how that goes). */
suspend fun StreamCore.openStream(stream: StreamItem): PlayableStream {
    val playable = resolveStream(stream)
    // The player was closed meanwhile: the core would go on fetching for nobody.
    if (!currentCoroutineContext().isActive) releaseTorrent(playable.url)
    currentCoroutineContext().ensureActive()
    return playable
}

/**
 * How far the video is loaded, for the seek bar: the player's own buffer ([bufferedMs]) and
 * what the app has fetched beyond it, measured by the size of the file.
 */
fun loadedUntil(bufferedMs: Long, durationMs: Long, status: TorrentStatus?): Long {
    if (status == null || status.size <= 0 || durationMs <= 0) return bufferedMs
    val more = status.ahead.toDouble() / status.size * durationMs
    return (bufferedMs + more.toLong()).coerceIn(bufferedMs, maxOf(bufferedMs, durationMs))
}

/**
 * [loadedUntil] through jumps. The core is asked only now and then: right after a jump its last
 * answer still counts from the old place, and the bar is not drawn again for a second. Until the
 * next answer the light part then ends where it ended, if nothing is missing on the way there.
 */
class LoadedPart(startMs: Long) {
    private var sinceMs = startMs // from here ...
    private var untilMs = startMs // ... to here the video is on the device
    private var old: TorrentStatus? = null // an answer from before the jump

    fun until(bufferedMs: Long, durationMs: Long, status: TorrentStatus?): Long {
        untilMs = if (status != null && status === old) maxOf(bufferedMs, untilMs) else loadedUntil(bufferedMs, durationMs, status)
        return untilMs
    }

    fun jumped(toMs: Long, status: TorrentStatus?) {
        if (toMs !in sinceMs..untilMs) {
            sinceMs = toMs
            untilMs = toMs
        }
        old = status
    }
}
