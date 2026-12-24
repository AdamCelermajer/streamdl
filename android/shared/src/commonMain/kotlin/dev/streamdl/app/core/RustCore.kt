package dev.streamdl.app.core

import dev.streamdl.app.bridge.BridgeInterface
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.EventListener
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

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
