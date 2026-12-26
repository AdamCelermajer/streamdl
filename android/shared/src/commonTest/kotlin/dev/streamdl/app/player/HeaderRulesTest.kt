package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeaderRulesTest {
    @Test
    fun whatIsNotKnownToBeHarmlessCanBeASecret() {
        for (name in listOf("Cookie", "authorization", "X-Token", "Range")) assertTrue(isSecretHeader(name), name)
        for (name in listOf("User-Agent", "REFERER", "Origin")) assertFalse(isSecretHeader(name), name)
    }

    @Test
    fun aPlaylistLinksToSegmentsKeysAndOtherPlaylists() {
        val text = "#EXTM3U\r\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.example/a,b\",IV=0x1\r\n#EXTINF:10,\r\n one.ts \r\n\r\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"a.m3u8\"\n/two.ts"
        assertEquals(listOf("https://k.example/a,b", "one.ts", "a.m3u8", "/two.ts"), playlistLinks(text))
    }
}
