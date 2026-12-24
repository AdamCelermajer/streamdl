package dev.streamdl.app.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * The one [StreamCore] of the process. The UI, the player and the download service all get it
 * here, so the Rust `Bridge` is created exactly once.
 */
object CoreProvider {
    /**
     * Creates the core: [RustCore] over the platform's `Bridge` (or [FakeCore] for UI work).
     * The platform sets this at start-up, before the first [get] (Android: `AppStartup.init`,
     * with the folders, the Keystore's data key and the connectivity;
     * iOS: `IosPlatform.start`, the same from the app's folders and the Keychain).
     */
    @Volatile
    var factory: (() -> StreamCore)? = null

    @Volatile
    private var instance: StreamCore? = null

    private val lock = SynchronizedObject()

    /** Blocks on the first call (loads the library, opens files): call off the main thread. */
    fun get(): StreamCore {
        instance?.let { return it }
        synchronized(lock) {
            instance?.let { return it }
            val create = factory ?: error("CoreProvider.factory is not set: the app sets it at start-up")
            val created = create()
            instance = created
            return created
        }
    }

    /** [get] off the main thread. */
    suspend fun await(): StreamCore = instance ?: withContext(ioDispatcher) { get() }
}
