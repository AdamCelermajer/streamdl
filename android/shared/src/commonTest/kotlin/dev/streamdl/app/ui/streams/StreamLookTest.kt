package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamLookTest {
    private fun stream(name: String?, description: String?, source: StreamSource = StreamSource.Url("https://example.org/a.mkv"), filename: String? = null, size: Long? = null) = StreamItem(
        id = "1", name = name, description = description, source = source, filename = filename, sizeBytes = size, headers = emptyMap(), bingeGroup = null,
        addonUrl = "", addonName = "Planet", kind = "movie", metaId = "tt1", videoId = "tt1", playable = true, downloadable = true,
    )

    private fun look(stream: StreamItem) = lookOf(stream, "Planet", "Charade")

    @Test
    fun readsATorrentsText() {
        val look = look(stream("Planet\n4k HDR", "Charade.1963.2160p.UHD.HDR10.x265\n👤 84 💾 14.2 GB ⚙️ Tracker\n🇬🇧 / 🇫🇷"))
        assertEquals("4K", look.quality)
        assertEquals("HDR", look.more)
        assertEquals("Charade.1963.2160p.UHD.HDR10.x265", look.name)
        assertEquals("14.2\u00A0GB", look.size)
        assertEquals(listOf("Planet", "84 seeders", "Tracker", "English, French"), look.facts)
        assertEquals(84, look.seeders)
    }

    @Test
    fun keepsTheMarkBeforeAnAddonsName() {
        assertEquals("4k", look(stream("[AB+] Planet 4k", null)).name)
        assertEquals(listOf("Planet", "AB+"), look(stream("[AB+] Planet\n1080p", "Charade.1963.1080p.WEB")).facts)
    }

    @Test
    fun saysOnceWhereAPageOpens() {
        val look = look(stream("Web page", "Opens in the browser", StreamSource.External("https://example.org/watch")))
        assertEquals("Web page", look.name)
        assertEquals(listOf("Planet", "Opens in the browser"), look.facts)
        assertEquals("", look.quality)
        assertNull(look.size)
    }

    @Test
    fun hasANameWhateverTheAddonSays() {
        assertEquals("Charade.mkv", look(stream(null, null, filename = "Charade.mkv")).name)
        assertEquals("1080p", look(stream("Planet 1080p", null)).name)
        assertEquals("Planet", look(stream(null, null)).name)
        assertEquals("1.5\u00A0GB", look(stream("Planet 1080p", null, size = 1_500_000_000)).size)
    }

    @Test
    fun leavesOutTheSmallPictures() {
        assertEquals("BluRay  HEVC  English", plain("🎥 BluRay 🎞️ HEVC 🇬🇧"))
        assertEquals("Fast  12 Mbps", plain("⚡ Fast · 12 Mbps"))
        assertEquals("Amélie 3", plain("Amélie 3"))
    }

    @Test
    fun putsTheStreamsInOrder() {
        val rows = listOf(
            stream("720p", "A.720p\n👤 5 💾 1 GB"), stream("1080p", "B.1080p\n👤 1 💾 2 GB"), stream("1080p", "C.1080p\n👤 9 💾 4 GB"), stream("Planet", "D"),
        ).map(::look)
        fun names(order: StreamOrder) = rows.inOrder(order) { it }.joinToString("") { it.name.take(1) }
        assertEquals("ABCD", names(StreamOrder.Addons))
        assertEquals("CBAD", names(StreamOrder.Quality))
        assertEquals("CBAD", names(StreamOrder.Largest))
        assertEquals("ABCD", names(StreamOrder.Smallest))
        assertEquals("CABD", names(StreamOrder.People))
    }
}
