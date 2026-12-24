package dev.streamdl.app.ui.common

import kotlin.test.Test
import kotlin.test.assertEquals

class OutsideTest {
    @Test
    fun aPlaceIsNamedByItsAddress() {
        for (url in listOf("https://www.youtube.com/watch?v=-K9ujx8vO_A", "https://youtu.be/abc", "http://m.youtube.com:80/x")) {
            assertEquals("in YouTube", placeOf(url), url)
        }
        for (url in listOf("https://example.org/watch?u=youtube.com", "https://notyoutube.com/x", "https://youtube.com@evil.example/x", "https://youtube.com.evil.example")) {
            assertEquals("in the browser", placeOf(url), url)
        }
        assertEquals("in this app", placeOf("stremio:///detail/movie/tt1"))
    }
}
