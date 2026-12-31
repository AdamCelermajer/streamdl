package dev.streamdl.app.core

import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.BridgeInterface
import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.bridge.CatalogPage
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.EventListener
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext

/**
 * The real core: every call goes to Rust through UniFFI (Android: libstremio_bridge.so over
 * JNA; iOS: the static library over cinterop). The platform creates the `Bridge` itself (the
 * class is per platform), this class is the same on both.
 */
class RustCore private constructor(
    private val bridge: BridgeInterface,
    override val events: SharedFlow<CoreEvent>,
) : StreamCore, BridgeInterface by bridge {

    override val isFake: Boolean = false

    // The large answers. The generated code reads them where the call was made, which is most often
    // the main thread: a series with a thousand episodes would hold up the screen.
    override suspend fun meta(kind: String, id: String): MetaDetail = away { bridge.meta(kind, id) }
    override suspend fun discover(query: DiscoverQuery): CatalogPage = away { bridge.discover(query) }
    override suspend fun savedHome(): List<HomeRow> = away { bridge.savedHome() }
    override suspend fun lookAhead(kind: String, id: String): MetaDetail = away { bridge.lookAhead(kind, id) }
    override suspend fun savedMeta(kind: String, id: String): MetaDetail? = away { bridge.savedMeta(kind, id) }
    override suspend fun calendar(refresh: Boolean): List<CalendarEpisode> = away { bridge.calendar(refresh) }
    override suspend fun savedCalendar(): List<CalendarEpisode> = away { bridge.savedCalendar() }
    override suspend fun addonCollection(refresh: Boolean): List<Addon> = away { bridge.addonCollection(refresh) }
    override suspend fun subtitles(addonUrl: String, kind: String, videoId: String, stream: StreamItem?): List<SubtitleTrack> =
        away { bridge.subtitles(addonUrl, kind, videoId, stream) }
    override suspend fun subtitleText(url: String, lang: String): String? = away { bridge.subtitleText(url, lang) }

    private suspend fun <T> away(call: suspend () -> T): T = withContext(Dispatchers.Default) { call() }

    companion object {
        /**
         * Opens the core: [newBridge] creates the platform's `Bridge(config, listener)`. Reads
         * files: call off the main thread.
         */
        fun create(newBridge: (EventListener) -> BridgeInterface): RustCore {
            // Rust calls onEvent from its runtime threads: tryEmit never blocks them. The buffer
            // is large; if a collector is that far behind, the oldest events are dropped (state
            // is always re-readable through the list calls).
            val flow = MutableSharedFlow<CoreEvent>(
                replay = 0,
                extraBufferCapacity = 256,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
            val listener = object : EventListener {
                override fun onEvent(event: CoreEvent) {
                    flow.tryEmit(event)
                }
            }
            return RustCore(newBridge(listener), flow)
        }
    }
}
