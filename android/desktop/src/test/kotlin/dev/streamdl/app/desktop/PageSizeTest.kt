package dev.streamdl.app.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class PageSizeTest {
    @Test
    fun it_goes_with_the_window() {
        assertEquals(1f, PageSize.grown(1880f, 1040f))
        assertEquals(1.02f, PageSize.grown(1920f, 1050f))
        // A 4K screen at 150 % and at 100 %.
        assertEquals(1.36f, PageSize.grown(2560f, 1440f))
        assertEquals(2.04f, PageSize.grown(3840f, 2160f))
        // A small one is not made too small to read.
        assertEquals(0.86f, PageSize.grown(1280f, 800f))
        assertEquals(0.86f, PageSize.grown(420f, 560f))
        // Wide and low.
        assertEquals(0.88f, PageSize.grown(3440f, 900f))
    }
}
