package dev.streamdl.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRulesTest {
    private val gb = 1024L * 1024 * 1024
    private val mb = 1024L * 1024

    @Test
    fun `an addon's headers go only to the server that was asked`() {
        // The request itself, and a redirect on the same server.
        assertTrue(addonHeadersGoTo("https", "files.example", 443, "https", "files.example", 443))
        assertTrue(addonHeadersGoTo("https", "files.example", 443, "https", "FILES.example", 443))
        assertTrue(addonHeadersGoTo("http", "192.168.1.5", 8080, "http", "192.168.1.5", 8080))
        // Another host, also a sub-domain or the parent domain.
        assertFalse(addonHeadersGoTo("https", "files.example", 443, "https", "cdn.other.example", 443))
        assertFalse(addonHeadersGoTo("https", "files.example", 443, "https", "cdn.files.example", 443))
        assertFalse(addonHeadersGoTo("https", "cdn.files.example", 443, "https", "files.example", 443))
        // From https to http: never, also on the same host.
        assertFalse(addonHeadersGoTo("https", "files.example", 443, "http", "files.example", 80))
        assertFalse(addonHeadersGoTo("https", "files.example", 443, "http", "files.example", 443))
        // The same host sending http on to https, on the usual ports.
        assertTrue(addonHeadersGoTo("http", "files.example", 80, "https", "files.example", 443))
        assertFalse(addonHeadersGoTo("http", "files.example", 8080, "https", "files.example", 443))
        // Another port is another server.
        assertFalse(addonHeadersGoTo("https", "files.example", 443, "https", "files.example", 8443))
        assertFalse(addonHeadersGoTo("http", "192.168.1.5", 8080, "http", "192.168.1.5", 9090))
    }

    @Test
    fun `the processor has 8K only where there is memory for it`() {
        // A television of 2 GB: 4K is tried, in the shape of a cinema too, and what does not say how large it is.
        assertTrue(fitsTheProcessor(3840, 2160, 2 * gb, is64Bit = false))
        assertTrue(fitsTheProcessor(4096, 2160, 2 * gb, is64Bit = false))
        assertTrue(fitsTheProcessor(-1, -1, 2 * gb, is64Bit = false))
        assertFalse(fitsTheProcessor(7680, 4320, 2 * gb, is64Bit = false))
        assertFalse(fitsTheProcessor(4320, 7680, 2 * gb, is64Bit = false))
        assertFalse(fitsTheProcessor(7680, 3200, 4 * gb, is64Bit = true))
        // Much memory is of no use to a process that cannot reach it.
        assertTrue(fitsTheProcessor(7680, 4320, 12 * gb, is64Bit = true))
        assertFalse(fitsTheProcessor(7680, 4320, 12 * gb, is64Bit = false))
    }

    @Test
    fun `a placeholder clip is known by its size or its name`() {
        // Far smaller than the addon said.
        assertTrue(isPlaceholderClip("video.mp4", 3 * mb, 2 * gb))
        // The clips' own names, with no size from the addon.
        assertTrue(isPlaceholderClip("downloading_v2.mp4", 3 * mb, null))
        assertTrue(isPlaceholderClip("FAILED_DOWNLOAD.mp4", 3 * mb, null))
        // A real file: as big as said, or big enough, or a small video with no size named.
        assertFalse(isPlaceholderClip("Film.2019.mkv", 2 * gb, 2 * gb))
        assertFalse(isPlaceholderClip("downloading_v2.mp4", 60 * mb, 2 * gb))
        assertFalse(isPlaceholderClip("trailer.mp4", 10 * mb, null))
        assertFalse(isPlaceholderClip("short.mp4", 10 * mb, 30 * mb))
        // No length known.
        assertFalse(isPlaceholderClip("downloading_v2.mp4", -1, 2 * gb))
    }

    @Test
    fun `only the whole file of a one-file video is judged as a placeholder clip`() {
        assertTrue(mayBePlaceholderClip(mainUri = true, position = 0, unbounded = true, progressive = true))
        // An HLS or DASH stream: its playlist and its segments are all small.
        assertFalse(mayBePlaceholderClip(mainUri = true, position = 0, unbounded = true, progressive = false))
        assertFalse(mayBePlaceholderClip(mainUri = false, position = 0, unbounded = true, progressive = true))
        // A part of the file: the length of the answer is the length that was asked for.
        assertFalse(mayBePlaceholderClip(mainUri = true, position = 0, unbounded = false, progressive = true))
        assertFalse(mayBePlaceholderClip(mainUri = true, position = 4096, unbounded = true, progressive = true))
    }

    @Test
    fun `manifests are told from video files`() {
        assertTrue(isManifest("/live/master.m3u8", null))
        assertTrue(isManifest("/vod/Manifest.MPD", null))
        assertTrue(isManifest("/x/video.ism/manifest(format=mpd-time-csf)", null))
        assertTrue(isManifest("/play/123", "application/vnd.apple.mpegurl; charset=utf-8"))
        assertTrue(isManifest("/play/123", "Application/DASH+XML"))
        assertFalse(isManifest("/dl/Film.2019.mkv", "video/x-matroska"))
        assertFalse(isManifest("/dl/123", "application/octet-stream"))
        assertFalse(isManifest("/dl/123", null))
        assertFalse(isManifest("", null))
    }

    @Test
    fun `a failure counts as the end only in the last seconds of a video that played`() {
        // A film: the last 5 s.
        assertTrue(failedAtTheEnd(positionMs = 5_996_000, durationMs = 6_000_000))
        assertFalse(failedAtTheEnd(positionMs = 5_990_000, durationMs = 6_000_000))
        // A 4 s clip that fails at its start, or early, has not ended.
        assertFalse(failedAtTheEnd(positionMs = 0, durationMs = 4_000))
        assertFalse(failedAtTheEnd(positionMs = 1_000, durationMs = 4_000))
        assertTrue(failedAtTheEnd(positionMs = 2_500, durationMs = 4_000))
        // Nothing known about the length.
        assertFalse(failedAtTheEnd(positionMs = 10_000, durationMs = 0))
        assertEquals(2_000, endTolerance(4_000))
        assertEquals(30_000, endTolerance(6_000_000))
    }

    @Test
    fun `a decoder is left out of every video only after two videos, the emulator's at once`() {
        val bans = DecoderBans()
        assertEquals(emptySet<String>(), bans.leftOutFor("a"))

        // One odd file: left out for that video only, however often it is opened.
        bans.blame("c2.qti.avc.decoder", "a")
        bans.blame("c2.qti.avc.decoder", "a")
        assertEquals(setOf("c2.qti.avc.decoder"), bans.leftOutFor("a"))
        assertEquals(emptySet<String>(), bans.leftOutFor("b"))

        // A second video: for every video.
        bans.blame("c2.qti.avc.decoder", "b")
        assertEquals(setOf("c2.qti.avc.decoder"), bans.leftOutFor("c"))

        // The emulator's decoders fail on every file.
        bans.blame("c2.goldfish.h264.decoder", "a")
        assertEquals(setOf("c2.qti.avc.decoder", "c2.goldfish.h264.decoder"), bans.leftOutFor("d"))

        // Another decoder is not touched.
        bans.blame("c2.exynos.hevc.decoder", "e")
        assertEquals(setOf("c2.qti.avc.decoder", "c2.goldfish.h264.decoder"), bans.leftOutFor("d"))
    }

    @Test
    fun `the subtitle menu names each track by language and source, preferred languages first`() {
        val tracks = listOf(
            SubtitleTrackInfo("es", "Spanish", "OpenSubtitles v3", "OpenSubtitles v3"),
            SubtitleTrackInfo("en", "English", "OpenSubtitles v3", "OpenSubtitles v3"),
            SubtitleTrackInfo("en", "English", "OpenSubtitles v3", "OpenSubtitles v3"),
            SubtitleTrackInfo("el", "Greek", "OpenSubtitles", "OpenSubtitles"),
            SubtitleTrackInfo("en", "English", "SDH", null),
            SubtitleTrackInfo(null, null, null, null),
            SubtitleTrackInfo("fr", "French", "OpenSubtitles", "OpenSubtitles"),
        )
        val lines = subtitleMenu(tracks, preferred = listOf("en", "es"))
        assertEquals(
            listOf(
                "English" to "SDH · In the video",
                "English" to "OpenSubtitles v3 · 1 of 2",
                "English" to "OpenSubtitles v3 · 2 of 2",
                "Spanish" to "OpenSubtitles v3",
                "French" to "OpenSubtitles",
                "Greek" to "OpenSubtitles",
                "Unknown language" to "In the video",
            ),
            lines.map { it.title to it.detail },
        )
        assertEquals(listOf(4, 1, 2, 0, 6, 3, 5), lines.map { it.index })

        // The language chosen last comes first; a region matches its language.
        val chosen = subtitleMenu(tracks, preferred = listOf("es", "en"))
        assertEquals("Spanish", chosen.first().title)
        val region = subtitleMenu(listOf(SubtitleTrackInfo("fr", "French", null, "A"), SubtitleTrackInfo("pt-br", "Portuguese (Brazil)", null, "A")), listOf("pt"))
        assertEquals("Portuguese (Brazil)", region.first().title)
    }

    @Test
    fun `what was played is kept in memory unless the file is very large`() {
        // An episode and a film as they are streamed mostly.
        assertTrue(backBufferMs(3 * gb, movie = false, text = "") >= 12_000)
        assertTrue(backBufferMs(12 * gb, movie = true, text = "") >= 12_000)
        // It would take the place of what is to come.
        assertEquals(0, backBufferMs(60 * gb, movie = true, text = ""))
        assertEquals(0, backBufferMs(12 * gb, movie = false, text = ""))
        // No size named: by the format.
        assertTrue(backBufferMs(null, movie = true, text = "Addon 1080p") > 0)
        assertEquals(0, backBufferMs(null, movie = true, text = "Addon"))
        assertEquals(0, backBufferMs(null, movie = true, text = "Addon 4K"))
        assertEquals(0, backBufferMs(null, movie = true, text = "Movie.1080p.BluRay.REMUX"))
    }

    @Test
    fun `what is loaded ahead fits into the memory of the device`() {
        val mib = 1024 * 1024L
        // A TV box with 1 GB (its system leaves 960 MB): well below the 96 MB an app may use.
        assertEquals(40 * mib, playerBufferBytes(96 * mib, 960 * mib).toLong())
        assertTrue(playerBufferBytes(192 * mib, 1900 * mib) in 100 * mib..136 * mib)
        assertEquals(160 * mib, playerBufferBytes(256 * mib, 7600 * mib).toLong())
        assertEquals(24 * mib, playerBufferBytes(64 * mib, 480 * mib).toLong())
    }

    @Test
    fun `the core keeps of a film what the device can spare`() {
        val mib = 1024L * 1024
        assertEquals(512 * mib, filmRoomBytes(7600 * mib, 3000 * mib))
        assertEquals(256 * mib, filmRoomBytes(7600 * mib, 3000 * mib, is64Bit = false))
        assertTrue(filmRoomBytes(1911 * mib, 640 * mib) in 200 * mib..240 * mib)
        assertTrue(filmRoomBytes(960 * mib, 150 * mib) in 45 * mib..60 * mib)
        assertEquals(32 * mib, filmRoomBytes(960 * mib, -10 * mib))
    }

    @Test
    fun `a small film is not loaded far ahead, and 10 s back are kept where they fit`() {
        val mib = 1024L * 1024
        assertEquals(150 * mib to 50 * mib, filmRoom(200 * mib, 0, 0.0))
        // 2 GB in two hours: not all of it for who looks in for a minute.
        filmRoom(512 * mib, 2000 * mib, 7200.0).let { (ahead, behind) -> assertTrue("$ahead $behind", ahead in 45 * mib..55 * mib && behind in 18 * mib..24 * mib) }
        // 60 GB in two hours: on a phone, and where there is little.
        filmRoom(512 * mib, 60_000 * mib, 7200.0).let { (ahead, behind) -> assertTrue("$ahead $behind", ahead + behind == 512 * mib && behind in 134 * mib..149 * mib) }
        assertEquals(150 * mib to 50 * mib, filmRoom(200 * mib, 60_000 * mib, 7200.0))
        filmRoom(32 * mib, 700 * mib, 7200.0).let { (ahead, _) -> assertEquals(24 * mib, ahead) }
    }

    @Test
    fun `a subtitle file is shown by itself only in a better language`() {
        val preferred = listOf("pl", "en")
        assertTrue(lateSubtitlesHelp(null, listOf("de", "en"), preferred))
        assertTrue(lateSubtitlesHelp("en", listOf("pl"), preferred))
        assertTrue(lateSubtitlesHelp("und", listOf("en-US"), preferred))
        assertFalse(lateSubtitlesHelp("en", listOf("en"), preferred))
        assertFalse(lateSubtitlesHelp("pl", listOf("en"), preferred))
        assertFalse(lateSubtitlesHelp(null, listOf("de", null), preferred))
        assertFalse(lateSubtitlesHelp(null, emptyList(), preferred))
        // The best of them, and of two that are as good the first.
        assertEquals(2, bestSubtitle(listOf("de", "en", "pl-PL", "pl"), preferred))
        assertNull(bestSubtitle(emptyList(), preferred))
    }

    @Test
    fun `a chip that names 10-bit films takes them in HDR too`() {
        val hevc = "video/hevc"
        val main = 1
        val main10 = 2
        val main10Hdr = 4096
        assertTrue(takesProfile(hevc, main10Hdr, listOf(main, main10)))
        assertTrue(takesProfile(hevc, main10, listOf(main, main10Hdr)))
        assertFalse(takesProfile(hevc, main10Hdr, listOf(main)))
        // 10-bit H.264: hardly any chip has it.
        assertFalse(takesProfile("video/avc", 16, listOf(1, 2, 8)))
    }
}
