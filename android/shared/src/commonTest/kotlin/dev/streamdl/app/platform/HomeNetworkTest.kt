package dev.streamdl.app.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeNetworkTest {
    @Test
    fun addressesAtHome() {
        for (url in listOf(
            "http://192.168.1.5:7000/manifest.json", "http://10.0.2.2/x", "https://172.16.0.1", "https://172.31.9.9/a", "http://169.254.3.4",
            "stremio://192.168.1.5:7000/manifest.json", "HTTP://USER:pw@192.168.1.5/x", "http://nas:7000/manifest.json", "http://nas.local/x",
            "http://NAS.LAN./x", "http://box.home.arpa", "https://192-168-1-5.519b6502d940.stremio.rocks:12470/x", "http://[fd12:3456::1]:80/x",
            "http://[fe80::1%25wlan0]/x",
        )) assertTrue(isHomeAddress(url), url)
    }

    @Test
    fun allOthers() {
        for (url in listOf(
            "https://v3-cinemeta.strem.io/manifest.json", "http://127.0.0.1:11470/x", "http://localhost:7000/x", "http://a.localhost/x", "http://[::1]:80/x",
            "http://8.8.8.8/x", "http://172.32.0.1", "http://193.168.1.5", "https://1-2-3-4.example.com", "https://10-things.example.com/x",
            "https://a.example/?u=http://192.168.1.5/x", "https://a.example/192.168.1.5", "https://192.168.1.5.example.com/x", "http://[2606:4700::1111]/x",
            "/storage/emulated/0/x.mkv", "", "http://", "file:///x",
        )) assertFalse(isHomeAddress(url), url)
    }
}
