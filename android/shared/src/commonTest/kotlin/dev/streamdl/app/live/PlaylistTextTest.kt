package dev.streamdl.app.live

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlaylistTextTest {
    @Test
    fun hlsAndDash() {
        assertEquals(OpenedAs.Hls, openedAs("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8\n"))
        assertEquals(OpenedAs.Hls, openedAs("\uFEFF#EXTM3U\r\n#EXT-X-TARGETDURATION:6\r\n#EXTINF:6,\r\nhttps://a.example/1.ts\r\n"))
        assertEquals(OpenedAs.Dash, openedAs("<?xml version=\"1.0\"?>\n<!-- made by x -->\n<MPD type=\"dynamic\">"))
        assertEquals(OpenedAs.Dash, openedAs("<MPD type=\"dynamic\">"))
    }

    @Test
    fun theSmallFilesOfRadioStations() {
        assertEquals(OpenedAs.Link("http://a.example:8000/live"), openedAs("#EXTM3U\n#EXTINF:-1,Station\nhttp://a.example:8000/live\n"))
        assertEquals(OpenedAs.Link("http://a.example:8000/live"), openedAs("http://a.example:8000/live\r\nhttp://b.example/live"))
        assertEquals(OpenedAs.Link("http://a.example/;stream.mp3"), openedAs("[playlist]\nNumberOfEntries=1\nFile1=http://a.example/;stream.mp3\nTitle1=Station\n"))
        assertEquals(OpenedAs.Link("http://a.example/live"), openedAs("<ASX version=\"3.0\"><Entry><Ref href=\"http://a.example/live\"/></Entry></ASX>"))
    }

    @Test
    fun noPlaylist() {
        for (text in listOf("", "<html><body>Not found</body></html>", "ID3\u0004\u0000", "#EXTM3U\n#EXTINF:-1,Station\nrtmp://a.example/live", "[playlist]\nFile1=file:///etc/passwd", "<?xml version=\"1.0\"?><rss/>")) {
            assertNull(openedAs(text), text)
        }
    }
}
