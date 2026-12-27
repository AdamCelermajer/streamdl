package dev.streamdl.app.core

import dev.streamdl.app.bridge.BridgeInterface
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.atomicfu.atomic

/**
 * The app's core as the UI and the platform code see it (docs/CONTRACT.md).
 *
 * All calls are the generated [BridgeInterface] (login, home, meta, requestStreams,
 * startDownload, offlineLibrary, ...): see its doc comments in
 * `dev/streamdl/app/bridge/stremio_bridge.kt`. Data types (MetaPreview, StreamItem,
 * DownloadItem, ...) are the generated ones from `dev.streamdl.app.bridge`.
 *
 * Two implementations: [RustCore] (the real one, libstremio_bridge.so) and [FakeCore]
 * (in-memory sample data; used when the app is built with `-PskipRust`).
 * Get the instance from [CoreProvider].
 *
 * - `suspend` functions can be called from any dispatcher.
 * - Other functions read memory or local files: call them off the main thread.
 * - Failing calls throw [CoreException]; show `throwable.userMessage()`.
 * - Never log these objects whole (`toString()`): BridgeConfig holds keys and sign-ins, stream and
 *   playable URLs can be signed links.
 */
interface StreamCore : BridgeInterface {
    /** Everything Rust pushes: streams per addon, download progress, change notifications. */
    val events: SharedFlow<CoreEvent>

    /** True for [FakeCore]. */
    val isFake: Boolean
}

private val requestIds = atomic(1L)

/**
 * A fresh id for [StreamCore.requestStreams]. Start collecting [StreamCore.events] for this id
 * first, then call `requestStreams(id, ...)`: events are not replayed.
 */
fun newRequestId(): Long = requestIds.getAndIncrement()

/** Text for the user: the `reason` of a [CoreException], else the exception's own message. */
fun Throwable.userMessage(): String = when (this) {
    is CoreException.Network -> reason
    is CoreException.Auth -> reason
    is CoreException.NotFound -> reason
    is CoreException.InvalidInput -> reason
    is CoreException.Storage -> reason
    is CoreException.Unsupported -> reason
    is CoreException.Internal -> reason
    is CoreException.WrongPin -> reason
    is CoreException.Locked -> reason
    else -> message ?: toString()
}
