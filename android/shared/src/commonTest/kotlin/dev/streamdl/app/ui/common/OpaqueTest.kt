package dev.streamdl.app.ui.common

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** (Asking for the ground is what a tile does each time it is painted.) */
class OpaqueTest {
    private var fades = 0
    private var fade = CompletableDeferred<Unit>()
    private var dimmed = false
    private val cover = Cover(CoroutineScope(Dispatchers.Unconfined), fade = {
        fades++
        fade.await()
    }) { dimmed }

    @Test
    fun a_picture_from_memory_hides_the_ground_at_once() {
        assertTrue(cover.showsGround())
        cover.comes(fades = false)
        assertFalse(cover.showsGround())
        assertEquals(0, fades)
    }

    @Test
    fun one_that_fades_in_hides_it_when_it_is_there() {
        cover.comes(fades = true)
        // The tile was made ahead of its row, and the picture has not been seen yet: so it has not begun to fade in.
        assertEquals(0, fades)
        assertTrue(cover.showsGround())
        assertTrue(cover.showsGround())
        assertEquals(1, fades)
        fade.complete(Unit)
        assertFalse(cover.showsGround())
    }

    @Test
    fun without_a_picture_the_ground_is_back() {
        cover.comes(fades = false)
        cover.goes()
        assertTrue(cover.showsGround())
        assertEquals(0, fades)
    }

    @Test
    fun a_fade_that_was_cut_short_does_not_count_for_the_next_picture() {
        cover.comes(fades = true)
        cover.showsGround()
        val first = fade
        cover.goes()
        fade = CompletableDeferred()
        cover.comes(fades = true)
        cover.showsGround()
        first.complete(Unit)
        assertTrue(cover.showsGround())
        fade.complete(Unit)
        assertFalse(cover.showsGround())
        assertEquals(2, fades)
    }

    @Test
    fun what_is_seen_through_keeps_its_ground() {
        cover.comes(fades = false)
        dimmed = true
        assertTrue(cover.showsGround())
        dimmed = false
        assertFalse(cover.showsGround())
    }
}
