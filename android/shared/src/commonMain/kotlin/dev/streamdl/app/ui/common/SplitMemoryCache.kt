package dev.streamdl.app.ui.common

import coil3.annotation.ExperimentalCoilApi
import coil3.memory.MemoryCache

/** More than a poster has or the picture of an episode, less than any still behind a page. */
private const val LARGE_BYTES = 2L shl 20

/**
 * Where there is little memory, large pictures and small ones have a part each. In one, four stills would be all of it: a
 * few titles looked at, and every poster of the rows would have to be made again.
 */
@OptIn(ExperimentalCoilApi::class)
internal class SplitMemoryCache(private val small: MemoryCache, private val large: MemoryCache) : MemoryCache {
    override val size: Long get() = small.size + large.size
    override val initialMaxSize: Long get() = small.initialMaxSize + large.initialMaxSize
    override var maxSize: Long
        get() = small.maxSize + large.maxSize
        set(value) {
            small.maxSize = share(small, value)
            large.maxSize = share(large, value)
        }
    override val keys: Set<MemoryCache.Key> get() = small.keys + large.keys

    override fun get(key: MemoryCache.Key): MemoryCache.Value? = small[key] ?: large[key]

    override fun set(key: MemoryCache.Key, value: MemoryCache.Value) {
        val isLarge = value.image.size > LARGE_BYTES
        // (Of a picture in two sizes the last one counts, as it does in one cache.)
        (if (isLarge) small else large).remove(key)
        (if (isLarge) large else small)[key] = value
    }

    override fun remove(key: MemoryCache.Key): Boolean {
        val wasSmall = small.remove(key)
        return large.remove(key) || wasSmall
    }

    override fun trimToSize(size: Long) {
        small.trimToSize(share(small, size))
        large.trimToSize(share(large, size))
    }

    override fun clear() {
        small.clear()
        large.clear()
    }

    /** What falls to a [part] of [bytes] for both. */
    private fun share(part: MemoryCache, bytes: Long): Long = bytes * part.initialMaxSize / initialMaxSize
}
