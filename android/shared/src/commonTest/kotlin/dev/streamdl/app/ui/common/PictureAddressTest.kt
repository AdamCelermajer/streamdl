package dev.streamdl.app.ui.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PictureAddressTest {
    @Test
    fun aLargePictureInSmall() {
        assertEquals("https://a.test/background/small/tt1/img", smallOf("https://a.test/background/medium/tt1/img"))
        assertEquals("https://a.test/t/p/w300/x.jpg", smallOf("https://a.test/t/p/original/x.jpg"))
    }

    @Test
    fun noSmallOneIsKnown() {
        assertNull(smallOf("https://a.test/background/small/tt1/img"))
        assertNull(smallOf("https://a.test/background/medium/picture.jpg"))
        assertNull(smallOf("https://a.test/t/p/w300/x.jpg"))
    }

    @Test
    fun asWideAsItsPlace() {
        assertEquals("https://a.test/t/p/w1280/x.jpg", fitted("https://a.test/t/p/original/x.jpg", 1080))
        assertEquals("https://a.test/tt1/1/2/w300.jpg", fitted("https://a.test/tt1/1/2/w780.jpg", 256))
        // A tenth too few is not seen.
        assertEquals("https://a.test/t/p/w300/x.jpg", fitted("https://a.test/t/p/w780/x.jpg", 330))
        assertEquals("https://a.test/t/p/w500/x.jpg", fitted("https://a.test/t/p/w780/x.jpg", 340))
    }

    @Test
    fun theOneThatIsNamed() {
        assertNull(fitted("https://a.test/t/p/w300/x.jpg", 900)) // never a larger one
        assertNull(fitted("https://a.test/t/p/original/x.jpg", 3000))
        assertNull(fitted("https://a.test/poster/small/tt1/img", 300))
        assertNull(fitted("https://a.test/pictures/w780.jpg", 300))
    }
}
