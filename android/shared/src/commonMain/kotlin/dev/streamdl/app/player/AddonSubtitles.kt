package dev.streamdl.app.player

import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * What the subtitle addons have for a video, asked for once and early: when the streams sheet
 * opens, or when a title's page can start the video with one tap. By the time the player needs
 * the list it is there, and the video need not wait for it. In memory only.
 */
object AddonSubtitles {
    private val asked = SubtitleRequests(CoroutineScope(SupervisorJob() + ioDispatcher)) { kind, videoId ->
        CoreProvider.await().subtitles(kind, videoId)
    }

    /** Asks now, for later. */
    fun prefetch(kind: String, videoId: String) {
        request(kind, videoId)
    }

    /**
     * The answer, on its way or already there (`isCompleted`); null when nothing can be asked
     * (no connection, no video). Never fails: no answer is an empty list.
     */
    fun request(kind: String, videoId: String): Deferred<List<SubtitleTrack>>? =
        if (kind.isBlank() || videoId.isBlank() || !Platform.current.isOnline()) null else asked.request(kind, videoId)
}

/** The requests of [AddonSubtitles]: the last [maxEntries] videos, each asked again after a while. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SubtitleRequests(
    private val scope: CoroutineScope,
    private val maxEntries: Int = 12,
    private val clock: () -> Long = ::monotonicMillis,
    private val fetch: suspend (kind: String, videoId: String) -> List<SubtitleTrack>,
) {
    private class Entry(val at: Long, val tracks: Deferred<List<SubtitleTrack>>)

    private val lock = SynchronizedObject()

    /** Oldest first. */
    private val entries = LinkedHashMap<String, Entry>()

    fun request(kind: String, videoId: String): Deferred<List<SubtitleTrack>> = synchronized(lock) {
        val key = "$kind|$videoId"
        entries[key]?.takeIf(::isFresh)?.let { return@synchronized it.tracks }
        entries.remove(key)
        val entry = Entry(clock(), scope.async { runCatching { fetch(kind, videoId) }.getOrDefault(emptyList()) })
        entries[key] = entry
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        entry.tracks
    }

    /** Links can expire, and an empty answer may be an addon that did not answer in time. */
    private fun isFresh(entry: Entry): Boolean {
        val age = clock() - entry.at
        val tracks = entry.tracks
        if (!tracks.isCompleted) return true
        return age < if (tracks.getCompleted().isEmpty()) EMPTY_MS else KEEP_MS
    }

    private companion object {
        const val KEEP_MS = 10 * 60_000L
        const val EMPTY_MS = 20_000L
    }
}
