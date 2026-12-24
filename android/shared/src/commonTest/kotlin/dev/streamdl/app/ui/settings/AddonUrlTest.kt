package dev.streamdl.app.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** [addonUrlProblem]: an addon address is checked before it is asked for. */
class AddonUrlTest {
    @Test
    fun manifestAndStremioLinksPass() {
        assertNull(addonUrlProblem("https://v3-cinemeta.strem.io/manifest.json"))
        assertNull(addonUrlProblem("  stremio://addon.example/manifest.json "))
        assertNull(addonUrlProblem("HTTP://192.168.1.20:7000/manifest.json"))
        assertNull(addonUrlProblem("http://localhost:7000/manifest.json"))
        assertNull(addonUrlProblem("http://raspberrypi:7000/manifest.json"))
        assertNull(addonUrlProblem("https://user:pass@addon.example.com/abc/manifest.json"))
    }

    @Test
    fun httpsNeedNotBeTyped() {
        assertNull(addonUrlProblem(" addon.example.com/manifest.json"))
        assertNull(addonUrlProblem("192.168.1.20:7000/manifest.json"))
        assertEquals("stremio://addon.example.com/manifest.json", addonAddress(" addon.example.com/manifest.json "))
        assertEquals("http://192.168.1.20:7000/manifest.json", addonAddress("http://192.168.1.20:7000/manifest.json"))
        assertEquals("", addonAddress("  "))
    }

    @Test
    fun typosAreRefused() {
        assertNotNull(addonUrlProblem(""))
        assertNotNull(addonUrlProblem("not-a-valid-url"))
        assertNotNull(addonUrlProblem("https://"))
        assertNotNull(addonUrlProblem("https://nohost/manifest.json"))
        assertNotNull(addonUrlProblem("https://a b.com/manifest.json"))
        assertNotNull(addonUrlProblem("ftp://example.com/manifest.json"))
    }
}
