package dev.streamdl.app.ui.tv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StillTest {
    @Test
    fun a_smaller_file_comes_before_one_of_several_megabytes() {
        assertEquals("https://a.test/t/p/w1280/x.jpg", quickStill("https://a.test/t/p/original/x.jpg"))
    }

    @Test
    fun a_still_that_is_small_already_is_the_only_one() {
        assertNull(quickStill("https://a.test/t/p/w1280/x.jpg"))
        assertNull(quickStill("https://a.test/background/medium/tt1/img"))
    }
}
