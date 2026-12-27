package dev.streamdl.app.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class PageSizeTest {
    @Test
    fun it_grows_with_a_large_window_only() {
        assertEquals(1f, PageSize.grown(1280f, 800f))
        assertEquals(1f, PageSize.grown(420f, 560f))
        assertEquals(1.05f, PageSize.grown(1920f, 1050f))
        // A 4K screen at 150 % and at 100 %.
        assertEquals(1.4f, PageSize.grown(2560f, 1392f))
        assertEquals(2.1f, PageSize.grown(3840f, 2100f))
        // Wide and low, narrow and high.
        assertEquals(1f, PageSize.grown(3440f, 900f))
        assertEquals(1f, PageSize.grown(1200f, 2100f))
    }
}
