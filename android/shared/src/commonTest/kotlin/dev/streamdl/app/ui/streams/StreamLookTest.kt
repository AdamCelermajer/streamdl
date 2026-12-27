package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamLookTest {
    private fun stream(
        name: String?, description: String?, source: StreamSource = StreamSource.Url("https://example.org/a.mkv"), filename: String? = null, size: Long? = null, kind: String = "movie",
    ) = StreamItem(
        id = "1", name = name, description = description, source = source, filename = filename, sizeBytes = size, headers = emptyMap(), bingeGroup = null,
        addonUrl = "", addonName = "Planet", kind = kind, metaId = "tt1", videoId = "tt1", playable = true, downloadable = true,
    )

    private fun look(stream: StreamItem) = lookOf(stream, "Planet", "Charade")

    /** "4K: Blu-ray, HDR" of a file with this name. */
    private fun said(file: String, kind: String = "movie") = look(stream("Planet", null, filename = file, kind = kind)).let { "${it.quality}: ${it.kind}" }

    @Test
    fun saysWhatAFileWasMadeFrom() {
        assertEquals("4K: Blu-ray remux, Dolby Vision", said("Charade.1963.2160p.UHD.BluRay.REMUX.DV.HEVC.TrueHD.7.1.Atmos-GROUP.mkv"))
        assertEquals("1080p: Blu-ray remux", said("Charade.1963.1080p.BDRemux.AVC.FLAC.mkv"))
        assertEquals("1080p: Blu-ray", said("Charade.1963.CRITERION.1080p.BluRay.x265.10bit.FLAC.1.0-GROUP.mkv"))
        assertEquals("720p: Blu-ray", said("Charade (1963) [720p] [BluRay].mp4"))
        assertEquals("1080p: Blu-ray", said("Charade.1963.1080p.Blu-ray.x264.mkv"))
        assertEquals("480p: Blu-ray", said("Charade.1963.480p.BRRip.XviD.avi"))
        assertEquals("1080p: Web", said("Charade.1963.1080p.WEB-DL.DDP5.1.H.264-GROUP.mkv"))
        assertEquals("1080p: Web", said("Charade.1963.1080p.WEBRip.x264.AAC.mp4"))
        assertEquals("1080p: Web", said("Charade 1963 1080p WEB h264-GROUP.mkv"))
        assertEquals("720p: Recorded from television", said("Charade.1963.720p.HDTV.x264.mkv"))
        assertEquals("576p: DVD", said("Charade.1963.576p.DVDRip.x264.mkv"))
        assertEquals("8K: Web", said("Charade.1963.4320p.WEB-DL.AV1.mkv"))
    }

    @Test
    fun saysTheKindWhereTheQualityIsNotKnown() {
        assertEquals("DVD: Copied from a DVD", said("Charade.1963.DVDRip.XviD.AC3.avi"))
        assertEquals("DVD: Restored", said("Charade.1963.Remastered.DVDRip.x264.mkv"))
        assertEquals("TV: Recorded from television", said("Charade.1963.PDTV.XviD.avi"))
        assertEquals("Web: From the web", said("Charade.1963.WEBRip.mkv"))
        assertEquals("Web: HDR", said("Charade.1963.WEB-DL.HDR.HEVC.mkv"))
        assertEquals("Blu-ray: Copied from a Blu-ray", said("Charade.1963.BDRip.x264.mkv"))
        assertEquals("VHS: Copied from a tape", said("Charade.1963.VHSRip.avi"))
        assertFalse(look(stream("Planet", null, filename = "Charade.1963.DVDRip.avi")).sharp)
        assertTrue(look(stream("Planet", null, filename = "Charade.1963.576p.DVDRip.avi")).sharp)
    }

    @Test
    fun warnsOfWhatWasFilmedOffAScreen() {
        assertEquals("CAM: Filmed in a cinema", said("Charade.1963.1080p.HDCAM.x264.mkv"))
        assertEquals("CAM: Filmed in a cinema", said("Charade.1963.HDTS.720p.mkv"))
        assertEquals("SCR: Advance copy", said("Charade.1963.DVDScr.XviD.avi"))
        // (As sharp as nothing, whatever it says.)
        assertEquals(0, look(stream("Planet", null, filename = "Charade.1963.1080p.HDCAM.mkv")).height)
    }

    @Test
    fun saysWhatThePictureCan() {
        assertEquals("4K: Web, HDR", said("Charade.1963.2160p.WEB-DL.HDR10.HEVC.DDP5.1.mkv"))
        assertEquals("4K: Web, HDR10+", said("Charade.1963.2160p.WEB-DL.HDR10+.HEVC.mkv"))
        assertEquals("4K: Web, HDR10+", said("Charade.1963.2160p.WEB-DL.HDR10Plus.HEVC.mkv"))
        assertEquals("4K: Web, Dolby Vision, HDR", said("Charade.1963.2160p.WEB-DL.DoVi.HDR.HEVC.mkv"))
        assertEquals("4K: Blu-ray, Dolby Vision, HDR10+", said("Charade.1963.2160p.BluRay.DV.HDR10P.x265.mkv"))
        assertEquals("4K: Recorded from television, HDR", said("Charade.1963.2160p.UHDTV.HLG.H265.ts"))
        assertEquals("1080p: Blu-ray, 3D", said("Charade.1963.3D.1080p.BluRay.Half-SBS.x264.mkv"))
        assertEquals("720p: Web", said("Charade.1963.720p.HDRip.WEB.x264.mkv"))
    }

    @Test
    fun saysWhichCutItIs() {
        assertEquals("1080p: Blu-ray, director’s cut", said("Charade.1963.Directors.Cut.1080p.BluRay.mkv"))
        assertEquals("1080p: Blu-ray, director’s cut", said("Charade (1963) Director's Cut 1080p BluRay.mkv"))
        assertEquals("1080p: Blu-ray, extended", said("Charade.1963.EXTENDED.1080p.BluRay.mkv"))
        assertEquals("1080p: Web, uncut", said("Charade.1963.UNRATED.1080p.WEBRip.mkv"))
        assertEquals("1080p: Restored", said("Charade.1963.4K.Remastered.1080p.x264.mkv"))
    }

    @Test
    fun saysThatItIsOneOfAWholeSeason() {
        assertEquals("1080p: Blu-ray, whole season", said("Charade.S01.1080p.BluRay.x265-GROUP", kind = "series"))
        assertEquals("1080p: Web, whole season", said("Charade Season 2 (1963) 1080p WEB-DL", kind = "series"))
        assertEquals("720p: Whole season", said("Charade.S01-S04.COMPLETE.720p", kind = "series"))
        assertEquals("1080p: Web", said("Charade.S01E04.1080p.WEB.h264-GROUP.mkv", kind = "series"))
        assertEquals("1080p: Web", said("Charade.1x04.1080p.WEB.mkv", kind = "series"))
        assertEquals("1080p: Web", said("Charade - Season 1 Episode 4 - 1080p WEB.mkv", kind = "series"))
        // The torrent is the season, the file one episode of it.
        val pack = look(stream("Planet\n1080p", "Charade.S01.1080p.BluRay.x265\n👤 53 💾 1.94 GB", filename = "Charade.S01E04.mkv", kind = "series"))
        assertEquals("Blu-ray, whole season", pack.kind)
        assertEquals("Charade.S01E04.mkv   Charade.S01.1080p.BluRay.x265", pack.written)
    }

    @Test
    fun readsATorrentsText() {
        val look = look(stream("Planet\n4k HDR", "Charade.1963.2160p.UHD.HDR10.x265\n👤 84 💾 14.2 GB ⚙️ Tracker\n🇬🇧 / 🇫🇷", filename = "Charade.1963.2160p.UHD.HDR10.x265.mkv"))
        assertEquals("4K", look.quality)
        assertEquals("HDR", look.kind)
        assertEquals("English, French", look.under)
        assertEquals("Charade.1963.2160p.UHD.HDR10.x265.mkv   Tracker", look.written)
        assertEquals("14.2\u00A0GB", look.size)
        assertEquals(84, look.seeders)
        assertNull(look(stream("Planet\n1080p", "Charade.1080p.WEB")).seeders)
    }

    @Test
    fun namesTheLanguages() {
        fun spoken(text: String) = look(stream("Planet\n1080p", "Charade.1963.1080p.$text")).under
        assertEquals("Russian, English", spoken("WEB\n👤 3 💾 1 GB\n🇷🇺 / 🇬🇧"))
        assertEquals("English and 4 more", spoken("WEB\n👤 3 💾 1 GB\n🇮🇹 / 🇬🇧 / 🇫🇷 / 🇩🇪 / 🇪🇸"))
        assertEquals("Hindi, English", spoken("WEB-DL.Hindi.English.x264"))
        assertEquals("Italian, English", spoken("BluRay.ITA.ENG.x264"))
        assertEquals("Several languages", spoken("BluRay.MULTi.x264"))
        assertEquals("French and more", spoken("BluRay.MULTi.TRUEFRENCH.x264"))
        assertNull(spoken("WEB.Multi.Subs.x264"))
        assertNull(spoken("WEB.Eng.Subs.x264"))
    }

    @Test
    fun keepsAllTheAddonWrote() {
        // More languages than are named one by one.
        assertTrue("Italian, English, French, German" in look(stream("Planet", "Charade.WEB\n💾 1 GB\n🇮🇹 / 🇬🇧 / 🇫🇷 / 🇩🇪")).written)
        assertEquals("Charade.1963.1080p.WEB   AB", look(stream("[AB] Planet\n1080p", "Charade.1963.1080p.WEB")).all)
        assertEquals("Charade.1080p.WEB   Fast  12 Mbps", look(stream("Planet Fast · 12 Mbps\n1080p WEB", "Charade.1080p.WEB")).written.removeSuffix("  1080p WEB"))
    }

    @Test
    fun saysIfItIsReady() {
        fun ready(name: String, description: String = "Charade.1963.1080p.WEB.mkv") = look(stream(name, description)).ready
        assertEquals(true, ready("[AB+] Planet\n1080p"))
        assertEquals(true, ready("[AB\u26A1] Planet\n1080p"))
        assertEquals(true, ready("Planet \u26A1\n1080p"))
        assertEquals(true, ready("Planet\n1080p", "\u26A1 Charade.1963.1080p.WEB.mkv"))
        assertEquals(true, ready("Planet\n1080p", "[AB+] Charade.1963.1080p.WEB.mkv"))
        assertEquals(false, ready("[AB download] Planet\n1080p"))
        assertEquals(false, ready("\u23F3 Planet\n1080p"))
        assertEquals(false, ready("Planet\n1080p", "Charade.1963.1080p.WEB.mkv\n\u23F3 AB"))
        assertEquals(false, ready("Planet\n1080p", "[AB download] Charade.1963.1080p.WEB.mkv"))
        assertNull(ready("[AB] Planet\n1080p"))
        assertNull(ready("Planet\n1080p", "[AB] Charade.1963.1080p.WEB.mkv"))
        assertNull(ready("Planet\n1080p"))
        // The film's own name.
        assertNull(lookOf(stream("Planet\n1080p", "Instant.Family.2018.1080p.WEB.mkv"), "Planet", "Instant Family").ready)
        assertEquals(true, lookOf(stream("[AB+] Planet\n1080p", "Instant.Family.2018.1080p.WEB.mkv"), "Planet", "Instant Family").ready)
    }

    @Test
    fun keepsTheMarkOfWhatIsReadyOutOfTheRow() {
        val named = look(stream("[AB+] Planet\n1080p", "Charade.1963.1080p.WEB.mkv"))
        assertEquals("Charade.1963.1080p.WEB.mkv", named.written)
        assertEquals("Charade.1963.1080p.WEB.mkv   AB+", named.all)
        assertEquals("Charade.mkv   AB download", look(stream("[AB download] Planet\n1080p", "Charade.mkv\nCharade")).let { "${it.kind}   ${it.all}" })
        val described = look(stream("Planet", "[AB+] Charade.mkv"))
        assertEquals("Charade.mkv", described.kind)
        assertEquals("", described.written)
        assertEquals("[AB+] Charade.mkv", described.all)
        assertEquals("Charade.1963.1080p.WEB.mkv   \u23F3", look(stream("\u23F3 Planet\n1080p", "Charade.1963.1080p.WEB.mkv")).all)
        // (Someone's name for a group, where nothing is said.)
        assertEquals("[AB] Charade.mkv", look(stream("Planet", "[AB] Charade.mkv")).kind)
    }

    @Test
    fun foldsWhatIsNotReady() {
        fun fold(all: String, stays: String = "") = all.toList().folded({ if (it.isUpperCase()) true else if (it.isDigit()) false else null }) { it in stays }
            .let { (shown, rest) -> shown.joinToString("") + "|" + rest.joinToString("") }
        assertEquals("ABC|12", fold("A1B2C"))
        // Nothing is ready: nothing is folded.
        assertEquals("1a2|", fold("1a2"))
        // Nothing said of it.
        assertEquals("aAb|1", fold("aA1b"))
        // Played last, or here already.
        assertEquals("A2|13", fold("A123", stays = "2"))
        assertEquals("AB|", fold("AB"))
        assertEquals("|", fold(""))
    }

    @Test
    fun saysOnceWhereAPageOpens() {
        val look = look(stream("Web page", "Opens in the browser", StreamSource.External("https://example.org/watch")))
        assertEquals("Web page", look.kind)
        assertEquals("Opens in the browser", look.under)
        assertEquals("", look.quality)
        assertNull(look.size)
    }

    @Test
    fun showsTheAddonsOwnTextWhenItSaysNothingOfTheFile() {
        assertEquals("Channel One, main feed", look(stream("Planet", "Channel One, main feed")).kind)
        assertEquals("Charade.mkv", look(stream(null, null, filename = "Charade.mkv")).kind)
        assertEquals("1080p: Charade.1080p.x264.mkv", said("Charade.1080p.x264.mkv"))
        assertEquals("Planet", look(stream("Planet 1080p", null)).kind)
        assertEquals("Planet", look(stream(null, null)).kind)
        assertEquals("1.5\u00A0GB", look(stream("Planet 1080p", null, size = 1_500_000_000)).size)
    }

    @Test
    fun leavesOutTheSmallPictures() {
        assertEquals("BluRay  HEVC  English", plain("🎥 BluRay 🎞️ HEVC 🇬🇧"))
        assertEquals("BluRay", plain("🎥 BluRay 🇬🇧 / 🇫🇷", flags = false))
        assertEquals("Fast  12 Mbps", plain("⚡ Fast · 12 Mbps"))
        assertEquals("Amélie 3", plain("Amélie 3"))
    }

    @Test
    fun putsTheStreamsInOrder() {
        val rows = listOf(
            stream("720p", "A.720p\n👤 5 💾 1 GB"), stream("1080p", "B.1080p\n👤 1 💾 2 GB"), stream("1080p", "C.1080p\n👤 9 💾 4 GB"), stream("Planet", "D"),
        ).map(::look)
        fun names(order: StreamOrder) = rows.inOrder(order) { it }.joinToString("") { it.kind.take(1) }
        assertEquals("ABCD", names(StreamOrder.Addons))
        assertEquals("CBAD", names(StreamOrder.Quality))
        assertEquals("CBAD", names(StreamOrder.Largest))
        assertEquals("ABCD", names(StreamOrder.Smallest))
        assertEquals("CABD", names(StreamOrder.People))
    }
}
