package dev.streamdl.app.ui.common

import coil3.Canvas
import coil3.Image
import coil3.memory.MemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SplitMemoryCacheTest {
    private class Picture(override val width: Int, override val height: Int) : Image {
        override val size: Long get() = width * height * 4L
        override val shareable: Boolean get() = true
        override fun draw(canvas: Canvas) = Unit
    }

    private fun part(megabytes: Int) = MemoryCache.Builder().maxSizeBytes(megabytes.toLong() shl 20).weakReferencesEnabled(false).build()
    private fun cache() = SplitMemoryCache(small = part(20), large = part(22))
    private fun key(name: String) = MemoryCache.Key(name)
    private fun MemoryCache.put(name: String, picture: Image) = set(key(name), MemoryCache.Value(picture))
    private fun poster() = Picture(224, 336)
    private fun still() = Picture(1792, 1008)

    @Test
    fun stills_do_not_push_out_the_posters() {
        val cache = cache()
        repeat(60) { cache.put("poster$it", poster()) }
        repeat(10) { cache.put("still$it", still()) }
        repeat(60) { assertNotNull(cache[key("poster$it")], "poster $it") }
        assertEquals(listOf("still7", "still8", "still9"), cache.keys.map { it.key }.filter { it.startsWith("still") }.sorted())
    }

    @Test
    fun the_picture_of_an_episode_is_a_small_one() {
        val cache = cache()
        repeat(3) { cache.put("still$it", still()) }
        repeat(10) { cache.put("episode$it", Picture(780, 439)) }
        repeat(3) { assertNotNull(cache[key("still$it")]) }
    }

    @Test
    fun of_two_sizes_of_a_picture_the_last_one_is_there() {
        val cache = cache()
        val large = still()
        val small = Picture(448, 252)
        cache.put("a", small)
        cache.put("a", large)
        assertSame(large, cache[key("a")]?.image)
        assertEquals(large.size, cache.size)
        cache.put("a", small)
        assertSame(small, cache[key("a")]?.image)
        assertEquals(small.size, cache.size)
    }

    @Test
    fun what_is_asked_of_the_cache_is_asked_of_both_parts() {
        val cache = cache()
        fun fill() {
            cache.put("poster", poster())
            cache.put("still", still())
        }
        assertEquals(42L shl 20, cache.maxSize)
        fill()
        assertTrue(cache.remove(key("still")) && cache.remove(key("poster")))
        assertFalse(cache.remove(key("still")))
        fill()
        cache.trimToSize(0)
        assertNull(cache[key("poster")])
        assertNull(cache[key("still")])
        fill()
        cache.clear()
        assertEquals(0, cache.size)
        cache.maxSize = 21L shl 20
        assertEquals(21L shl 20, cache.maxSize)
        // Half as many of each kind.
        repeat(10) { cache.put("still$it", still()) }
        repeat(60) { cache.put("poster$it", poster()) }
        assertEquals(1, cache.keys.count { it.key.startsWith("still") })
        assertEquals((10L shl 20) / poster().size, cache.keys.count { it.key.startsWith("poster") }.toLong())
    }
}
