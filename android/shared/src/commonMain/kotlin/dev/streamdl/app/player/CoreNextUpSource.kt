package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.torrents.releaseTorrent
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.detail.savedDetailOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What one addon says to the streams request [id]. It can come in two groups: the streams that were
 * with the title's details, and what the addon answers.
 */
internal class AddonAnswer(private val id: Long, private val addonUrl: String) {
    private var expected = 1
    private val groups = ArrayList<StreamGroup>()

    /** The whole request is over. */
    var finished = false
        private set

    /** Takes the next event. True: nothing more comes from this addon. */
    fun isWhole(event: CoreEvent): Boolean {
        when {
            event is CoreEvent.StreamsStarted && event.requestId == id -> expected = event.addonUrls.count { it == addonUrl }.coerceAtLeast(1)
            event is CoreEvent.StreamsLoaded && event.requestId == id && event.group.addonUrl == addonUrl -> groups += event.group
            event is CoreEvent.StreamsFinished && event.requestId == id -> finished = true
        }
        return finished || groups.size >= expected
    }

    /** Finished without a word from it: the addon was removed. */
    fun streams(): List<StreamItem> {
        val streams = groups.flatMap { it.streams }
        if (streams.isEmpty()) {
            groups.firstNotNullOfOrNull { it.error }?.let { throw CoreException.Network(it) }
            if (groups.isEmpty() && !finished) throw CoreException.Network("The addon did not answer.")
        }
        return streams
    }
}

/** [NextUpSource] of the app: the core, the title's page as it was loaded last, and the connection. */
object CoreNextUpSource : NextUpSource {
    override suspend fun episodes(kind: String, metaId: String): EpisodeList? {
        // Most often the title's page was just open.
        TitleCache.details(kind, metaId)?.let { return EpisodeList(it.videos) }
        val core = CoreProvider.await()
        try {
            return EpisodeList(core.meta(kind, metaId).videos)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CoreException) {
            // No connection: the downloaded episodes are still known.
        }
        return withContext(ioDispatcher) { savedDetailOf(core.offlineLibrary(), metaId) }?.let { EpisodeList(it.videos, complete = false) }
    }

    /** The core leaves out downloads whose file is gone. */
    override suspend fun download(metaId: String, videoId: String): String? = withContext(ioDispatcher) {
        CoreProvider.get().downloadBadges(metaId).firstOrNull { it.videoId == videoId && it.state == DownloadState.COMPLETED }?.filePath
    }

    override suspend fun lastStream(metaId: String, videoId: String): StreamItem? =
        withContext(ioDispatcher) { CoreProvider.get().lastStream(metaId, videoId) }

    /** The core asks all addons; this waits for the one, then the others need not go on. */
    override suspend fun streams(addonUrl: String, kind: String, metaId: String, videoId: String): List<StreamItem> {
        val core = CoreProvider.await()
        val id = newRequestId()
        val answer = AddonAnswer(id, addonUrl)
        try {
            withTimeoutOrNull(LIMIT_MS) {
                core.events
                    .onSubscription { withContext(ioDispatcher) { core.requestStreams(id, kind, metaId, videoId) } }
                    .first(answer::isWhole)
            }
            return answer.streams()
        } finally {
            if (!answer.finished) CoroutineScope(ioDispatcher).launch { runCatching { core.cancelStreams(id) } }
        }
    }

    override suspend fun resolve(stream: StreamItem): PlayableStream = CoreProvider.await().resolveStream(stream)

    /** A torrent the app fetches itself: the core stops fetching it. */
    override fun giveBack(url: String) = releaseTorrent(url)

    /** As before every torrent that is watched ([dev.streamdl.app.torrents.TorrentGate.before]). */
    override fun asksFirst(stream: StreamItem): Boolean = Torrents.gate.waitsForWifi(stream)

    override fun isOnline(): Boolean = Platform.current.isOnline()

    override fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?) = AddonSubtitles.prefetch(kind, videoId, stream)

    /** The core gives an addon less than this; it only guards against an event that got lost. */
    private const val LIMIT_MS = 60_000L
}
