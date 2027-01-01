package dev.streamdl.app.ui.streams

import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.platform.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [pickStream]: the stream behind the download button, from the texts real addons send. */
class SmartPickTest {
    private val gb = 1_000_000_000L

    private fun stream(
        name: String, description: String = "", size: Long? = null, filename: String? = null, downloadable: Boolean = true,
    ) = StreamItem(
        id = "$name|$description", name = name, description = description, source = StreamSource.Url("https://files.example/v"),
        filename = filename, sizeBytes = size, headers = emptyMap(), bingeGroup = null,
        addonUrl = "https://addon.example/manifest.json", addonName = "Addon", kind = "series", metaId = "tt1", videoId = "tt1:1:2",
        playable = downloadable, downloadable = downloadable,
    )

    /** As Examplio with a key writes them. */
    private fun examplio(quality: String, release: String, size: String, seeders: Int = 100, flags: String = "", cached: Boolean = true) =
        stream(if (cached) "[TB+] Examplio\n$quality" else "[TB download] Examplio\n$quality", "$release\n👤 $seeders 💾 $size ⚙️ Tracker\n$flags".trim())

    private val wish = SmartWish(title = "Some Show", movie = false, limitBytes = 5 * gb, maxHeight = 2160, minutes = 50)

    private fun pick(vararg streams: StreamItem, wish: SmartWish = this.wish) = pickStream(streams.toList(), wish)?.description?.lines()?.first()

    @Test
    fun onlyTheDownloaderCanCapAnUnknownSizePlaylist() {
        val hls = stream("1080p").copy(source = StreamSource.Url("https://files.example/master.M3U8?token=a#b"))
        val download = wish.copy(enforceHlsLimit = true)
        assertEquals(hls, pickStream(listOf(hls), download))
        assertNull(pickStream(listOf(hls), wish))
        assertFalse(isAcceptable(hls.copy(sizeBytes = 6 * gb), download))
        assertFalse(isAcceptable(hls.copy(downloadable = false), download))
        assertFalse(isAcceptable(hls, download.copy(maxHeight = 720)))
        assertFalse(isAcceptable(hls.copy(source = StreamSource.Url("https://files.example/v?name=.m3u8")), download))
        assertFalse(isAcceptable(stream("1080p"), download))
    }

    @Test
    fun theBestQualityUnderTheLimit() {
        assertEquals(
            "Some.Show.S01E02.1080p.WEB-DL.DDP5.1.H.264-GRP",
            pick(
                examplio("720p", "Some.Show.S01E02.720p.WEB-DL.H.264-GRP", "1.1 GB"),
                examplio("4k HDR", "Some.Show.S01E02.2160p.WEB-DL.DV.HDR.H.265-GRP", "8.4 GB"),
                examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.DDP5.1.H.264-GRP", "3.2 GB"),
                examplio("1080p", "Some.Show.S01E02.1080p.WEBRip.x265-TINY", "600 MB"),
            ),
        )
        // 4K that fits wins over 1080p ...
        val small4k = examplio("4k HDR", "Some.Show.S01E02.2160p.WEB.HDR.H265-GRP", "4.1 GB")
        val good1080 = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264-GRP", "3.2 GB")
        assertEquals("Some.Show.S01E02.2160p.WEB.HDR.H265-GRP", pick(good1080, small4k))
        // ... not above the quality the user set, and not when there are hardly any bits in it.
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.H.264-GRP", pick(small4k, good1080, wish = wish.copy(maxHeight = 1080)))
        assertNull(pick(examplio("4320p HDR", "Some.Show.S01E02.4320p.AI.HDR.x265-X", "4.5 GB")))
        val starved = examplio("4k", "Some.Show.S01E02.2160p.WEBRip.x264-X", "500 MB")
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.H.264-GRP", pick(starved, good1080))
    }

    @Test
    fun whatPlaysInThePlaceOf8K() {
        val film = MetaSnapshot("tt1", "movie", "Some Film", null, null, null, null, "tt1", null, null, null, null, null)
        val eight = examplio("4320p", "Some.Film.2021.4320p.AI.HDR.x265-X", "90 GB")
        val four = examplio("4k HDR", "Some.Film.2021.2160p.UHD.BluRay.HDR.x265-GRP", "48 GB")
        val full = examplio("1080p", "Some.Film.2021.1080p.BluRay.x264-GRP", "14 GB")
        assertTrue(isLargerThan4K(eight, "Some Film"))
        assertTrue(isLargerThan4K(examplio("8K", "Some.Film.2021.8K.AI.Upscale.x265-X", "90 GB"), "Some Film"))
        assertFalse(isLargerThan4K(four, "Some Film"))
        // (Scanned in 8K, and sold in 4K.)
        assertFalse(isLargerThan4K(examplio("4k", "Some.Film.2021.8K.Remaster.2160p.WEB-DL.x265-GRP", "20 GB"), "Some Film"))
        assertFalse(isLargerThan4K(stream("Some Film"), "Some Film"))
        // The 4K one, however large it is and wherever it stands.
        assertEquals(four, upTo4K(listOf(eight, full, four), film))
        // One that is ready goes before one that has to be fetched first.
        assertEquals(full, upTo4K(listOf(eight, examplio("4k HDR", "Some.Film.2021.2160p.UHD.BluRay.HDR.x265-GRP", "48 GB", cached = false), full), film))
        // One that can only be watched is as good.
        val watched = four.copy(downloadable = false)
        assertEquals(watched, upTo4K(listOf(eight, watched), film))
        // Never another one of 8K, nor one that does not play.
        assertNull(upTo4K(listOf(eight, eight.copy(id = "2"), four.copy(playable = false)), film))
    }

    @Test
    fun theLimitCountsAsAddonsDo() {
        val two = SmartPrefs(episodeGb = 2).wishFor(MetaSnapshot("tt1", "series", "Some Show", null, null, null, null, "tt1:1:2", 1, 2, null, null, null), null, "en")
        assertNotNull(pickStream(listOf(examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264-GRP", "1.9 GB")), two))
        val larger = listOf(examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264-GRP", "2.1 GB"))
        assertNull(pickStream(larger, two))
        assertEquals("No stream under 2\u00A0GB. Pick one yourself.", whyNothingFits(larger, two))
    }

    @Test
    fun whatToTryNext() {
        fun link(name: String, height: Int, extra: String = "") = stream("Direct\n${height}p", "Some.Show.S01E02.${height}p.WEB-DL.$extra 💾 3 GB", filename = name)
        val best = link("a", 1080)
        val second = link("b", 720)
        val others = (1..6).map { link("c$it", 1080) }
        // The best first, no more than four after it, the better ones before the worse one.
        assertEquals(listOf(best) + others.take(4), pickStreams(listOf(second, best) + others, wish))
        assertEquals(listOf(best, second), pickStreams(listOf(second, best), wish))
        // Not one in a language nobody asked for, nor a torrent in the place of a link.
        val dub = link("d", 1080, "ITA")
        val torrent = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL", "3 GB").copy(source = StreamSource.Torrent("a".repeat(40), null, emptyList()))
        assertEquals(listOf(best), pickStreams(listOf(best, dub, torrent.copy(name = "x\n720p")), wish))
        assertTrue(pickStreams(emptyList(), wish).isEmpty())
        // Where a torrent is downloaded only while the app is on screen, any link that fits comes first.
        val shared = torrent.copy(name = "x\n2160p", description = "👤 500 💾 4 GB")
        assertEquals(shared, pickStream(listOf(shared, dub), wish))
        assertEquals(listOf(dub), pickStreams(listOf(shared, dub), wish.copy(linksFirst = true)))
        assertEquals(shared, pickStream(listOf(shared), wish.copy(linksFirst = true)))
    }

    @Test
    fun moreOfWhatWorked() {
        val web = stream("A\n1080p", "Some.Show.S01E02.1080p.WEB-DL 💾 3 GB").copy(bingeGroup = "a")
        val rip = stream("B\n1080p", "Some.Show.S01E02.1080p.WEBRip 💾 2.5 GB").copy(bingeGroup = "b")
        val small = stream("C\n720p", "Some.Show.S01E02.720p.WEB-DL 💾 2 GB").copy(bingeGroup = "c")
        val all = listOf(web, rip, small)
        assertEquals(web, pickStream(all, wish))
        assertEquals(rip, pickStream(all, wish.copy(worked = "b")))
        // Not at the cost of the picture.
        assertEquals(web, pickStream(all, wish.copy(worked = "c")))
    }

    @Test
    fun theLimitIsNeverExceeded() {
        val streams = listOf(examplio("1080p", "Some.Show.S01E02.1080p.BluRay.REMUX", "9 GB"), stream("Direct\n1080p", "Some.Show.S01E02.1080p.mkv"))
        assertNull(pickStream(streams, wish))
        assertTrue(whyNothingFits(streams, wish)!!.contains("under 5\u00A0GB"))
        // With no limit both will do: the better one is taken.
        assertEquals(streams[0], pickStream(streams, wish.copy(limitBytes = null)))
        // The addon's own number counts, not the text; addons count 1024.
        assertNull(pickStream(listOf(stream("1080p", "x 2 GB", size = 6 * gb)), wish))
        assertNull(pickStream(listOf(examplio("1080p", "Some.Show.S01E02.1080p", "4.9 GB")), wish))
        assertNotNull(pickStream(listOf(examplio("1080p", "Some.Show.S01E02.1080p", "4.6 GB")), wish))
    }

    @Test
    fun aSeasonPackIsMeasuredByTheFile() {
        assertEquals((1.5 * (1L shl 30)).toLong(), sizeIn("Some.Show.S01.1080p 📦 24 GB\nfile.mkv\n👤 10 💾 1.5 GB ⚙️ X"))
        assertEquals(700L shl 20, sizeIn("Size: 700 MB"))
        assertEquals((1.25 * (1L shl 30)).toLong(), sizeIn("1,25 GiB"))
        assertNull(sizeIn("25 Mbps, 5.1 audio"))
    }

    @Test
    fun noCinemaRecordings() {
        val movie = SmartWish(title = "Cam", movie = true, limitBytes = null, maxHeight = 2160)
        assertFalse(isAcceptable(examplio("CAM", "New.Movie.2026.1080p.HDCAM.x264", "2 GB"), movie))
        assertFalse(isAcceptable(examplio("1080p", "New Movie 2026 1080p TELESYNC", "2 GB"), movie))
        assertFalse(isAcceptable(examplio("1080p", "New.Movie.2026.TS.1080p.x264", "2 GB"), movie))
        assertFalse(isAcceptable(examplio("1080p", "New.Movie.2009.3D.HSBS.1080p", "2 GB"), movie))
        // A title that reads like one, and a file ending that does.
        assertTrue(isAcceptable(examplio("1080p", "Cam.2018.1080p.WEB-DL.H264.ts", "2 GB"), movie))
        assertTrue(isAcceptable(stream("Cam\n1080p", "2 GB", size = 2 * gb), movie))
    }

    @Test
    fun aDubInAnotherLanguageIsTheLastChoice() {
        val italian = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.iTALiAN", "4 GB", flags = "🇮🇹")
        val english720 = examplio("720p", "Some.Show.S01E02.720p.WEB-DL", "1.2 GB")
        val both = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.ITA.ENG", "4 GB", flags = "🇬🇧 / 🇮🇹")
        assertEquals("Some.Show.S01E02.720p.WEB-DL", pick(italian, english720))
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.ITA.ENG", pick(italian, english720, both))
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.iTALiAN", pick(italian))
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.iTALiAN", pick(italian, english720, wish = wish.copy(languages = setOf("en", "it"))))
        // The title's own words are no language, and Korean is the original sound.
        val job = SmartWish(title = "The Italian Job", movie = true, limitBytes = 5 * gb, maxHeight = 2160)
        assertFalse(factsOf(examplio("1080p", "The.Italian.Job.1969.1080p.BluRay", "4 GB"), job.title).isForeignDub(setOf("en")))
        assertFalse(factsOf(stream("1080p", "The Italian Job"), job.title).isForeignDub(setOf("en")))
        assertFalse(factsOf(examplio("1080p", "Drama.S01E02.KOREAN.1080p", "2 GB", flags = "🇰🇷"), "Drama").isForeignDub(setOf("en")))
    }

    @Test
    fun whatTheAddonsServiceHasComesFirst() {
        val waiting = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.A", "3 GB", cached = false)
        val ready = examplio("1080p", "Some.Show.S01E02.1080p.WEBRip.B", "2.8 GB")
        assertEquals("Some.Show.S01E02.1080p.WEBRip.B", pick(waiting, ready))
        val dead = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.C", "3 GB", seeders = 0, cached = false)
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.A", pick(dead, waiting))
        assertEquals(true, factsOf(stream("[TB⚡] Planet\n1080p"), "").cached)
        assertEquals(false, factsOf(stream("[TB⬇️] Planet\n1080p"), "").cached)
        assertNull(factsOf(stream("Planet\n1080p"), "").cached)
    }

    /** As Examplio without an account writes them. */
    private fun torrent(quality: String, release: String, size: String, seeders: Int?) =
        stream("Examplio\n$quality", listOfNotNull(release, "\uD83D\uDC64 $seeders \uD83D\uDCBE $size".takeIf { seeders != null } ?: "\uD83D\uDCBE $size").joinToString("\n"))
            .copy(source = StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList()))

    @Test
    fun torrentsNeedPeopleWhoShareThem() {
        val good1080 = torrent("1080p", "Some.Show.S01E02.1080p.WEB-DL.A", "3 GB", 80)
        val weak1080 = torrent("1080p", "Some.Show.S01E02.1080p.WEB-DL.B", "3.4 GB", 4)
        val good720 = torrent("720p", "Some.Show.S01E02.720p.WEB-DL.C", "1.2 GB", 150)
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.A", pick(weak1080, good720, good1080))
        // Four people for 1080p are less than 150 for 720p.
        assertEquals("Some.Show.S01E02.720p.WEB-DL.C", pick(weak1080, good720))
        // Better than nothing; but not with nobody at all, and then it is said.
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.B", pick(weak1080))
        val dead = torrent("1080p", "Some.Show.S01E02.1080p.WEB-DL.D", "3 GB", 0)
        assertNull(pick(dead))
        assertTrue(whyNothingFits(listOf(dead), wish)!!.startsWith("No stream with seeders"))
        // Not said how many: after those that many share, before those hardly anybody does.
        val unknown = torrent("1080p", "Some.Show.S01E02.1080p.WEB-DL.E", "3 GB", null)
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.A", pick(unknown, good1080))
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.E", pick(weak1080, unknown))
        // A link does not depend on them, whatever its text says.
        val link = stream("Ready\n1080p", "Some.Show.S01E02.1080p.WEB-DL.F\n\uD83D\uDC64 0 \uD83D\uDCBE 3 GB")
        assertEquals("Some.Show.S01E02.1080p.WEB-DL.F", pick(link))
    }

    @Test
    fun whatAStreamSaysAboutItself() {
        val planet = factsOf(stream("[TB⚡] Planet\n2160p", "📄 Some.Show.S01E02.mkv\n📹 HEVC • DV\n⭐ BluRay REMUX\n👤 7 💾 12.3 GB\n🇬🇧/🇫🇷"), "Some Show")
        assertEquals(2160, planet.height)
        assertEquals(MadeFrom.REMUX, planet.made)
        assertTrue(planet.hevc && planet.onlyDolbyVision)
        assertEquals(7, planet.seeders)
        assertEquals(setOf("en", "fr"), planet.audio)
        assertEquals(1080, factsOf(stream("Addon", "Movie 1999 4K Remastered 1080p BluRay x265"), "Movie").height)
        assertEquals(1080, factsOf(stream("Addon", filename = "Movie.1999.1080p.UHD.BluRay.mkv"), "Movie").height)
        assertEquals(2160, factsOf(stream("Examplio\n4k DV | HDR"), "Movie").height)
        assertNull(factsOf(stream("Addon", "Movie"), "Movie").height)
    }

    @Test
    fun whyThereIsNothing() {
        assertNull(whyNothingFits(emptyList(), wish))
        val torrent = stream("1080p", downloadable = false).copy(source = StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList()))
        assertEquals("Torrents are off.", whyNothingFits(listOf(torrent), wish, noTorrents = "Torrents are off"))
        val page = stream("Page", downloadable = false).copy(source = StreamSource.External("https://www.youtube.com/watch?v=x"))
        assertEquals("None of these streams can be downloaded.", whyNothingFits(listOf(page), wish, noTorrents = "Torrents are off"))
        val cam = examplio("CAM", "Some.Show.S01E02.HDCAM", "1 GB")
        assertTrue(whyNothingFits(listOf(cam), wish)!!.startsWith("No stream fits"))
    }

    @Test
    fun messagesAndRuntimes() {
        assertEquals("4K · 4.4\u00A0GB", describePick(examplio("4k", "Some.Show.S01E02.2160p", "4.1 GB"), "Some Show"))
        assertEquals("", describePick(stream("Addon", "A file"), "Some Show"))
        assertEquals(45, runtimeMinutes("45 min"))
        assertEquals(112, runtimeMinutes("1h 52min"))
        assertEquals(120, runtimeMinutes("2 h"))
        assertEquals(58, runtimeMinutes("58"))
        assertNull(runtimeMinutes("unknown"))
        assertNull(runtimeMinutes(null))
    }

    @Test
    fun subtitlesInAWantedLanguage() {
        val plain = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264-ONE", "3.2 GB", seeders = 120)
        fun with(words: String) = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264.$words-TWO", "3.2 GB", seeders = 100)
        fun facts(words: String) = factsOf(with(words), "Some Show")
        fun wins(words: String, vararg wanted: String) = pick(plain, with(words), wish = wish.copy(subtitles = wanted.toList()))!!.endsWith("TWO")
        assertEquals(setOf("ro"), facts("RoSubbed.Rum.Subs").subtitles)
        assertEquals(setOf("en", "it", "fr"), facts("Subs.ENG.ITA.FRE").subtitles)
        assertEquals(setOf("en"), facts("ESub").subtitles)
        assertTrue(facts("MSubs").severalSubtitles && facts("Multi.Subs").severalSubtitles)
        assertTrue(wins("Romanian.Subs", "ro") && wins("MSubs", "ro") && wins("Eng.Subs", "ro", "en"))
        // In another language they are no help, and they never decide over the quality.
        assertFalse(wins("Eng.Subs", "ro") || wins("Eng.Subs"))
        assertEquals(
            "Some.Show.S01E02.1080p.WEB-DL.H.264-ONE",
            pick(plain, examplio("720p", "Some.Show.S01E02.720p.WEB-DL.H.264.Romanian.Subs-TWO", "1.5 GB"), wish = wish.copy(subtitles = listOf("ro"))),
        )
    }

    /** They only tell two alike apart: a video is picked whatever is said about its subtitles, or if nothing is. */
    @Test
    fun aVideoIsPickedAlsoWhereNobodyNamesTheSubtitles() {
        val romanian = wish.copy(subtitles = listOf("ro"))
        val silent = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264-ONE", "1.5 GB")
        val others = examplio("1080p", "Some.Show.S01E02.1080p.WEB-DL.H.264.Subs.ENG.ITA-TWO", "1.5 GB")
        for (offered in listOf(listOf(silent), listOf(others), listOf(silent, others)))
            assertEquals(pick(*offered.toTypedArray(), wish = wish.copy(subtitles = emptyList())), assertNotNull(pick(*offered.toTypedArray(), wish = romanian)))
        // Nor is a worse picture taken for them.
        val small = examplio("480p", "Some.Show.S01E02.480p.WEB-DL.H.264.Romanian.Subs-THREE", "0.3 GB")
        assertEquals(pick(silent), pick(silent, small, wish = romanian))
    }

    @Test
    fun subtitlesInThePicture() {
        val plain = examplio("720p", "Some.Show.S01E02.720p.WEB-DL.H.264-ONE", "1.5 GB")
        val french = examplio("1080p", "Some.Show.S01E02.VOSTFR.1080p.WEB-DL.H.264-TWO", "3.2 GB")
        assertEquals("fr", factsOf(french, "Some Show").burntIn)
        assertEquals("Some.Show.S01E02.720p.WEB-DL.H.264-ONE", pick(plain, french))
        assertEquals("Some.Show.S01E02.VOSTFR.1080p.WEB-DL.H.264-TWO", pick(plain, french, wish = wish.copy(subtitles = listOf("fr"))))
    }

    @Test
    fun whichSubtitlesAreMissing() {
        assertNull(missingSubtitles(listOf("ro", "en"), listOf("rum", "eng", "eng"), "S01E02"))
        assertNull(missingSubtitles(listOf("pt-br"), listOf("por"), "S01E02"))
        assertEquals("No Romanian subtitles found for S01E02", missingSubtitles(listOf("ro"), emptyList(), "S01E02"))
        assertEquals("No Romanian or English subtitles found for S01E02", missingSubtitles(listOf("ro", "en"), emptyList(), "S01E02"))
        assertEquals("No subtitles found for S01E02", missingSubtitles(listOf("ro", "en", "fr"), emptyList(), "S01E02"))
        assertEquals("Only English subtitles found for S01E02", missingSubtitles(listOf("ro", "en"), listOf("eng"), "S01E02"))
    }

    @Test
    fun theSettingsAreKeptAndUsed() {
        val store = object : KeyValueStore {
            val values = HashMap<String, String?>()
            override fun getString(key: String) = values[key]
            override fun putString(key: String, value: String?) { values[key] = value }
            override fun getBoolean(key: String, default: Boolean) = default
            override fun putBoolean(key: String, value: Boolean) = Unit
        }
        val prefs = SmartPrefsStore(store)
        assertEquals(SmartPrefs(), prefs.load())
        val mine = SmartPrefs(episodeGb = 0, movieGb = 10, maxHeight = 1080, subtitles = emptyList())
        prefs.save(mine)
        assertEquals(mine, prefs.load())
        val two = mine.copy(subtitles = listOf("ro", "pt-br"))
        prefs.save(two)
        assertEquals(two, prefs.load())
        // As older versions wrote it, and with one that is not known any more.
        store.values["smart_subtitles"] = "he"
        assertEquals(listOf("he"), prefs.load().subtitles)
        store.values["smart_subtitles"] = "xx,en"
        assertEquals(listOf("en"), prefs.load().subtitles)
        store.values["smart_episode_gb"] = "77"
        assertEquals(2, prefs.load().episodeGb)

        val episode = MetaSnapshot("tt1", "series", "Some Show", null, null, null, null, "tt1:1:2", 1, 2, null, null, null)
        assertNull(mine.wishFor(episode, "45 min", "PL").limitBytes)
        val movie = mine.wishFor(episode.copy(season = null, episode = null), null, "PL")
        assertEquals(10L shl 30, movie.limitBytes)
        assertTrue(movie.movie && movie.subtitles.isEmpty())
        assertEquals(setOf("en", "pl"), movie.languages)
    }
}
