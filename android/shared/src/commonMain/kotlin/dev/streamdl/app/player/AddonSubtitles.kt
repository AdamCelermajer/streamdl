package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What the subtitle addons have for a video, asked for once and as soon as it is known what will be played: when a
 * title's page can start it with one tap, or the next episode is found. By the time the player needs the list it is there,
 * and the video need not wait for it. In memory only.
 */
object AddonSubtitles {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val asked = SubtitleRequests(scope) { CoreProvider.await().subtitles(it.addon, it.kind, it.videoId, it.stream) }

    /** Asks now, for later. */
    fun prefetch(kind: String, videoId: String, stream: StreamItem?) {
        if (canAsk(kind, videoId)) scope.launch { answers(kind, videoId, stream) }
    }

    /**
     * What the addons have, in their order: at once what is there already, and all of it again whenever another one has
     * answered; it ends with the last of them. [stream]: what is played (addons look for the subtitles made for that file).
     * Null when nothing can be asked (no connection, no video). Never fails: no answer is an empty list.
     */
    fun request(kind: String, videoId: String, stream: StreamItem?): Flow<List<SubtitleTrack>>? =
        if (!canAsk(kind, videoId)) null else flow { emitAll(answers(kind, videoId, stream).asTheyCome()) }

    private fun canAsk(kind: String, videoId: String) = kind.isNotBlank() && videoId.isNotBlank() && Platform.current.isOnline()

    private suspend fun answers(kind: String, videoId: String, stream: StreamItem?): List<Deferred<List<SubtitleTrack>>> =
        runCatching { CoreProvider.await().subtitleAddons(kind, videoId) }.getOrDefault(emptyList())
            .map { addon -> asked.request(SubtitleQuestion(addon, kind, videoId, stream)) }
}

/** What stands in a subtitle file, whatever it is written in. Null: it is not to be had, or there is nothing in it. */
internal suspend fun subtitleText(url: String, lang: String): String? = try {
    CoreProvider.await().subtitleText(url, lang)
} catch (t: Throwable) {
    if (t is CancellationException) throw t
    null
}

/** What is there of them, and again whenever there is more. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun List<Deferred<List<SubtitleTrack>>>.asTheyCome(): Flow<List<SubtitleTrack>> =
    channelFlow {
        forEach { answer ->
            launch {
                answer.join()
                send(Unit)
            }
        }
    }.map { filter { it.isCompleted }.flatMap { it.getCompleted() } }.distinctUntilChanged()

/** One addon asked about one video, and the file of it that is played. */
internal class SubtitleQuestion(val addon: String, val kind: String, val videoId: String, val stream: StreamItem?) {
    /** (A link has a new key now and then: the same file by its name is the same question.) */
    val key = listOf(addon, kind, videoId, stream?.let { it.filename ?: (it.source as? StreamSource.Url)?.url }, stream?.sizeBytes).joinToString("|")
}

/** The requests of [AddonSubtitles]: the last [maxEntries], each asked again after a while. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SubtitleRequests(
    private val scope: CoroutineScope,
    private val maxEntries: Int = 60,
    private val clock: () -> Long = ::monotonicMillis,
    private val fetch: suspend (SubtitleQuestion) -> List<SubtitleTrack>,
) {
    private class Entry(val at: Long, val tracks: Deferred<List<SubtitleTrack>>)

    private val lock = SynchronizedObject()

    /** Oldest first. */
    private val entries = LinkedHashMap<String, Entry>()

    fun request(question: SubtitleQuestion): Deferred<List<SubtitleTrack>> = synchronized(lock) {
        entries[question.key]?.takeIf(::isFresh)?.let { return@synchronized it.tracks }
        entries.remove(question.key)
        val entry = Entry(clock(), scope.async { runCatching { fetch(question) }.getOrDefault(emptyList()) })
        entries[question.key] = entry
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
