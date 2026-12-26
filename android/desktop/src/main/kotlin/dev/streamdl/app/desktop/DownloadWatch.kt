package dev.streamdl.app.desktop

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.core.StreamCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

/** What the downloads mean for the app as a whole: may it end, may the computer sleep, is there something to tell. */
internal class DownloadWatch {
    private val _active = MutableStateFlow(false)
    private val _busy = MutableStateFlow(false)
    private val _finished = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Something downloads or waits for its turn, or finished videos go to another folder. */
    val active: StateFlow<Boolean> = _active

    /** [active], and for a moment after it: the last notification has to be seen. */
    val busy: StateFlow<Boolean> = _busy

    /** The names of videos that are downloaded now. */
    val finished: SharedFlow<String> = _finished

    private var items: List<DownloadItem> = emptyList()
    private var moving = false
    private var calm: Job? = null

    suspend fun run(core: StreamCore, scope: CoroutineScope) {
        core.events
            .onSubscription { emit(CoreEvent.DownloadsChanged(core.downloads())) }
            .filter { it is CoreEvent.DownloadsChanged || it is CoreEvent.OfflineLibraryChanged }
            .collect { event ->
                runCatching {
                    if (event is CoreEvent.DownloadsChanged) queue(core, event.items) else moving = core.storageStats().moving
                    show(moving || items.any(::isActive), scope)
                }
            }
    }

    private fun queue(core: StreamCore, now: List<DownloadItem>) {
        val left = now.mapTo(HashSet()) { it.id }
        val gone = items.filter { it.id !in left && isActive(it) }
        items = now
        for (item in gone) {
            val there = core.downloadBadges(item.metaId).any { it.downloadId == item.id && it.state == DownloadState.COMPLETED }
            if (there) _finished.tryEmit(listOf(item.title, item.subtitle).filter { it.isNotBlank() }.joinToString("  "))
        }
    }

    private fun show(now: Boolean, scope: CoroutineScope) {
        if (now == _active.value) return
        _active.value = now
        calm?.cancel()
        if (now) _busy.value = true else calm = scope.launch {
            delay(LAST_WORD_MS)
            _busy.value = false
        }
    }

    private fun isActive(item: DownloadItem) = item.state == DownloadState.QUEUED || item.state == DownloadState.PREPARING || item.state == DownloadState.DOWNLOADING

    private companion object {
        const val LAST_WORD_MS = 8_000L
    }
}
