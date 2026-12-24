package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.PlayableStream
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
        var finished = false
        try {
            val event = withTimeoutOrNull(LIMIT_MS) {
                core.events
                    .onSubscription { withContext(ioDispatcher) { core.requestStreams(id, kind, metaId, videoId) } }
                    .first { (it is CoreEvent.StreamsLoaded && it.requestId == id && it.group.addonUrl == addonUrl) || (it is CoreEvent.StreamsFinished && it.requestId == id) }
            } ?: throw CoreException.Network("The addon did not answer.")
            // Finished without a word from it: the addon was removed.
            finished = event is CoreEvent.StreamsFinished
            val group = (event as? CoreEvent.StreamsLoaded)?.group ?: return emptyList()
            group.error?.let { throw CoreException.Network(it) }
            return group.streams
        } finally {
            if (!finished) CoroutineScope(ioDispatcher).launch { runCatching { core.cancelStreams(id) } }
        }
    }

    override suspend fun resolve(stream: StreamItem): PlayableStream = CoreProvider.await().resolveStream(stream)

    /** A torrent the app fetches itself: the core stops fetching it. */
    override fun giveBack(url: String) = releaseTorrent(url)

    /** As before every torrent that is watched ([dev.streamdl.app.torrents.TorrentGate.before]). */
    override fun asksFirst(stream: StreamItem): Boolean = Torrents.gate.waitsForWifi(stream)

    override fun isOnline(): Boolean = Platform.current.isOnline()

    override fun prefetchSubtitles(kind: String, videoId: String) = AddonSubtitles.prefetch(kind, videoId)

    /** The core gives an addon less than this; it only guards against an event that got lost. */
    private const val LIMIT_MS = 60_000L
}
