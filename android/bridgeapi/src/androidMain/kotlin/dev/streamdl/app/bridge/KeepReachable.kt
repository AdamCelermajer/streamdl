package dev.streamdl.app.bridge

import java.lang.ref.Reference

/** `Reference.reachabilityFence` came with Android 9. */
private val hasFence = runCatching { Reference::class.java.getMethod("reachabilityFence", Any::class.java) }.isSuccess

/**
 * Called by the generated bindings (`splitUniffiBindings` puts it there): [thing] is not finalized
 * before this. On Android 8 a lock on it has the same effect.
 */
@Suppress("NewApi")
internal fun keepReachable(thing: Any) {
    if (hasFence) Reference.reachabilityFence(thing) else synchronized(thing) {}
}
