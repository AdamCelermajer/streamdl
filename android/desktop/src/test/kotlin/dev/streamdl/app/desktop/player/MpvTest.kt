package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.player.SmallServer.Reply
import dev.streamdl.app.platform.AppPlatform
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.EngineState
import dev.streamdl.app.player.EngineVideo
import dev.streamdl.app.player.SubtitleFile
import dev.streamdl.app.player.SubtitleStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.net.URL
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SUBTITLE = "1\n00:00:00,000 --> 00:00:50,000\nHello\n"

/** With a real mpv, where the system has one. */
class MpvTest {
    private object Nothing : KeyValueStore {
        override fun getString(key: String): String? = null
        override fun putString(key: String, value: String?) = Unit
        override fun getBoolean(key: String, default: Boolean) = default
        override fun putBoolean(key: String, value: Boolean) = Unit
    }

    private class Playing(val mpv: Mpv, val engine: MpvEngine) {
        suspend fun wait(what: () -> Boolean): Boolean = withTimeoutOrNull(15_000) {
            while (!what()) delay(20)
            true
        } ?: false
    }

    private fun play(url: String, headers: List<Pair<String, String>> = emptyList(), language: String? = null, test: suspend Playing.() -> Unit) {
        assumeTrue(runCatching { LibMpv.instance }.isSuccess)
        // (There is no core here.)
        SubtitleFetch.text = { url, _ -> runCatching { URL(url).readText() }.getOrNull() }
        Platform.current = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppPlatform::class.java)) { _, method, _ -> Nothing.takeIf { method.name == "settings" } } as AppPlatform
        val scope = CoroutineScope(Dispatchers.Default)
        val mpv = Mpv()
        try {
            mpv.drawInto(0, mapOf("vo" to "null", "ao" to "null", "force-window" to "no"))
            val engine = MpvEngine(mpv, listOf("en"), scope)
            engine.open(EngineVideo(url, false, headers, 0, SubtitleStyle(), language))
            runBlocking { Playing(mpv, engine).test() }
        } finally {
            mpv.close()
            runBlocking { mpv.gone() }
            scope.cancel()
        }
    }

    /** FFmpeg can be told not to follow them since version 8.1. (The app comes with a newer one; the system's can be older.) */
    private fun knowsRedirects(): Boolean {
        val lib = runCatching { LibMpv.instance }.getOrNull() ?: return false
        val mpv = lib.mpv_create()!!
        lib.mpv_set_option_string(mpv, "vo", "null")
        lib.mpv_initialize(mpv)
        val version = lib.mpv_get_property_string(mpv, "ffmpeg-version")!!.getString(0)
        lib.mpv_terminate_destroy(mpv)
        return version.removePrefix("n").substringBefore('.').toIntOrNull()?.let { it > 8 } ?: true
    }

    private val secret = listOf("X-Token" to "t")
    private val list = Reply("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\na.wav\n#EXTINF:10,\nb.wav\n#EXT-X-ENDLIST\n".toByteArray(), "application/vnd.apple.mpegurl")
    private val video = Reply(SmallServer.wav(10), "audio/wav")

    @Test
    fun subtitles_of_a_disc_give_way_to_a_file_with_the_same_times() {
        fun file(offsetMs: Int) = File.createTempFile("lines", ".srt").apply {
            deleteOnExit()
            writeText((0 until 40).joinToString("\n") { n -> (n * 2000 + offsetMs).let { "%d\n00:%02d:%02d,%03d --> 00:%02d:%02d,900\nLine\n".format(n + 1, it / 60_000, it / 1000 % 60, it % 1000, it / 60_000, it / 1000 % 60) } })
        }
        val film = Reply(checkNotNull(javaClass.getResourceAsStream("/disc-subtitles.mkv")).readBytes(), "video/x-matroska")
        SmallServer { _, _ -> film }.use { server ->
            play("${server.url}/film.mkv") {
                assertTrue(wait { engine.subtitleTracks().isNotEmpty() })
                val pictures = engine.subtitleTracks().single().id
                engine.selectSubtitle(pictures)
                engine.addSubtitle(SubtitleFile(file(40).path, true, "eng", null, ""), select = false)
                engine.setRate(8f)
                delay(3000)
                // Who has chosen the pictures keeps them.
                engine.state()
                assertEquals(pictures, engine.currentSubtitle())
            }
            play("${server.url}/film.mkv", language = "en") {
                assertTrue(wait { engine.currentSubtitle() >= 0 })
                engine.addSubtitle(SubtitleFile(file(700).path, true, "eng", "late", ""), select = false)
                engine.addSubtitle(SubtitleFile(file(40).path, true, "eng", "right", ""), select = false)
                val right = engine.subtitleTracks().last().id
                engine.setRate(3f)
                assertTrue(wait { engine.state(); engine.currentSubtitle() == right })
            }
        }
    }

    /** The film's own are English, and marked as those that a player shows by itself. */
    @Test
    fun no_subtitle_starts_by_itself() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/disc-subtitles.mkv")).readBytes()
        // Matroska's "FlagDefault", and the length and the value of it: "no" for both tracks of this film, which stand at its beginning.
        val flags = (0 until 600).filter { bytes[it] == 0x88.toByte() && bytes[it + 1] == 0x81.toByte() && bytes[it + 2] == 0.toByte() }
        assertEquals(2, flags.size)
        flags.forEach { bytes[it + 2] = 1 }
        val film = Reply(bytes, "video/x-matroska")
        SmallServer { _, _ -> film }.use { server ->
            for ((language, shown) in listOf(null to false, "ro" to false, "en" to true)) play("${server.url}/film.mkv", language = language) {
                assertTrue(wait { engine.subtitleTracks().isNotEmpty() && engine.isPlaying() })
                delay(500)
                assertEquals(shown, engine.currentSubtitle() >= 0, "$language")
            }
        }
    }

    @Test
    fun a_secret_stays_where_it_was_meant_to_go() = SmallServer { _, _ -> video }.use { other ->
        assumeTrue(knowsRedirects())
        // It sends on to another server once it was looked at.
        SmallServer { _, before -> if (before == 0) video else Reply(to = "${other.url}/x.wav") }.use { server ->
            play("${server.url}/a.wav", secret) { assertTrue(wait { engine.state() == EngineState.ERROR }) }
            assertEquals(2, server.told.size)
        }
        SmallServer { path, before -> if (path == "/l.m3u8") list else if (before == 0) video else Reply(to = "${other.url}/x.wav") }.use { server ->
            play("${server.url}/l.m3u8", secret) { assertTrue(wait { server.asked.count { it == "/a.wav" } > 1 && engine.state() == EngineState.ERROR }) }
        }
        assertEquals(emptyList(), other.told.toList())
        assertEquals(emptyList(), other.asked.toList())
    }

    @Test
    fun a_secret_is_sent_where_it_belongs() = SmallServer { path, _ -> if (path == "/l.m3u8") list else video }.use { server ->
        play("${server.url}/l.m3u8", secret) { assertTrue(wait { engine.isPlaying() }) }
        assertEquals(server.asked.toList(), server.told.toList())
    }

    @Test
    fun others_are_sent_on_as_ever() = SmallServer { _, _ -> video }.use { other ->
        SmallServer { path, _ -> if (path == "/l.m3u8") list else Reply(to = other.url + path) }.use { server ->
            for (path in listOf("/c.wav", "/l.m3u8")) play(server.url + path, listOf("User-Agent" to "Me")) { assertTrue(wait { engine.isPlaying() }, path) }
        }
    }

    @Test
    fun a_jump_the_server_cannot_do_changes_nothing() = SmallServer { _, _ -> Reply(SmallServer.wav(600), "audio/wav", ranges = false) }.use { server ->
        play("${server.url}/a.wav") {
            assertTrue(wait { engine.isPlaying() && engine.positionMs() > 0 })
            for (paused in listOf(false, true)) {
                if (paused) engine.pause()
                delay(300)
                engine.seekTo(500_000)
                delay(700)
                assertTrue(engine.positionMs() in 1..30_000, "${engine.positionMs()}")
            }
        }
    }

    @Test
    fun a_jump_counts_at_once() = SmallServer { _, _ -> Reply(SmallServer.wav(600), "audio/wav") }.use { server ->
        play("${server.url}/a.wav") {
            assertTrue(wait { engine.isPlaying() && engine.positionMs() > 0 })
            engine.pause()
            engine.seekTo(500_000)
            repeat(20) {
                assertTrue(engine.positionMs() in 499_000..501_000, "${engine.positionMs()}")
                delay(30)
            }
        }
    }

    @Test
    fun less_work_for_each_picture_does_not_interrupt_the_video() = SmallServer { _, _ -> Reply(pictures(), "video/x-yuv4mpeg") }.use { server ->
        play("${server.url}/a.y4m") {
            var known: List<MpvTrack>? = null
            assertTrue(wait { mpv.state.value.let { now -> if (now.loaded && known == null) known = now.tracks }; engine.isPlaying() && engine.positionMs() > 200 })
            // What it is is known as soon as it is there: how it is shown depends on it.
            assertEquals(listOf("video 64x64 10.0"), known?.map { "${it.kind} ${it.width}x${it.height} ${it.fps}" })
            val watch = CoroutineScope(Dispatchers.Unconfined).launch { mpv.state.collect { assertFalse(it.seeking) } }
            for (step in listOf(VideoQuality.CHEAP, VideoQuality.LEAST, VideoQuality.BACK)) {
                mpv.setAll(step)
                delay(300)
                assertTrue(watch.isActive, "$step")
            }
            watch.cancel()
        }
    }

    @Test
    fun the_shape_of_the_picture() {
        // (The dots of the second are twice as wide as they are high.)
        for ((dots, shape) in listOf("1:1" to 1.0, "2:1" to 2.0)) SmallServer { _, _ -> Reply(pictures(dots), "video/x-yuv4mpeg") }.use { server ->
            play("${server.url}/a.y4m") { assertTrue(wait { mpv.state.value.shape == shape }, dots) }
        }
    }

    /** (With the core only: -Pnatives=<its folder>.) */
    @Test
    fun a_list_in_the_place_of_a_film_opens_no_file_here() = withFile("private.wav", SmallServer.wav(10)) { file ->
        assumeTrue(FilmBytes.opener != null)
        // (The byte 1: with it this is no text, and not handed to mpv as a playlist.)
        val lists = listOf("#EXTM3U\n#\u0001\n$file\n", "# mpv EDL v0\n#\u0001\n$file\n")
        for (list in lists) SmallServer { _, _ -> Reply(list.toByteArray(), "video/x-matroska") }.use { server ->
            play("${server.url}/a.mkv") { assertTrue(wait { assertFalse(engine.isPlaying()); engine.state() == EngineState.ERROR }) }
        }
    }

    @Test
    fun a_subtitle_file_opens_no_other_file() = withFile("private.srt", SUBTITLE.toByteArray()) { file ->
        val list = "# mpv EDL v0\n$file\n"
        SmallServer { path, _ -> if (path == "/a.wav") Reply(SmallServer.wav(60), "audio/wav") else Reply((if (path == "/list") list else SUBTITLE).toByteArray()) }.use { server ->
            play("${server.url}/a.wav") {
                assertTrue(wait { engine.isPlaying() })
                for (path in listOf("list", "plain")) engine.addSubtitle(SubtitleFile("${server.url}/$path", false, "eng", path, "Test"), select = false)
                fun added() = mpv.state.value.tracks.filter { it.kind == "sub" }.map { it.title }
                engine.selectSubtitle(engine.subtitleTracks()[0].id)
                assertTrue(wait { "/list" in server.asked })
                delay(1000)
                assertEquals(emptyList(), added())
                engine.selectSubtitle(engine.subtitleTracks()[1].id)
                assertTrue(wait { added() == listOf("plain") })
            }
        }
    }

    @Test
    fun another_file_is_shown_where_the_first_is_not_to_be_had() =
        SmallServer { path, _ -> if (path == "/a.wav") Reply(SmallServer.wav(60), "audio/wav") else if ("gone" in path) Reply(to = "http://127.0.0.1:1/") else Reply(SUBTITLE.toByteArray()) }.use { server ->
            fun file(name: String, language: String) = SubtitleFile("${server.url}/$name", false, language, name, "Test")
            fun Playing.shown() = mpv.state.value.tracks.firstOrNull { it.kind == "sub" && it.selected }?.title
            play("${server.url}/a.wav", language = "de") {
                engine.addSubtitle(file("gone1", "ger"), select = true)
                engine.addSubtitle(file("english", "eng"), select = false)
                engine.addSubtitle(file("gone2", "ger"), select = false)
                assertTrue(wait { engine.state(); "/gone2" in server.asked })
                delay(500)
                // An addon answers later.
                engine.addSubtitle(file("german", "ger"), select = false)
                assertTrue(wait { engine.state(); shown() == "german" })
                val german = engine.currentSubtitle()
                // One chosen by hand: what is there stays.
                engine.selectSubtitle(engine.subtitleTracks()[0].id)
                assertTrue(wait { server.asked.count { it == "/gone1" } == 2 && engine.currentSubtitle() == german })
                delay(500)
                assertEquals("german", shown())
                engine.selectSubtitle(-1)
                assertTrue(wait { shown() == null })
            }
        }

    private fun withFile(name: String, bytes: ByteArray, test: (File) -> Unit) {
        val folder = Files.createTempDirectory("mpv").toFile()
        try {
            test(folder.resolve(name).apply { writeBytes(bytes) })
        } finally {
            folder.deleteRecursively()
        }
    }

    /** 10 s of black. (Its bytes are no text, which would be taken for a playlist.) */
    private fun pictures(dots: String = "1:1"): ByteArray = ByteArrayOutputStream().apply {
        write("YUV4MPEG2 W64 H64 F10:1 Ip A$dots C420jpeg\n".toByteArray())
        repeat(100) {
            write("FRAME\n".toByteArray())
            write(ByteArray(64 * 64 * 3 / 2) { if (it < 64 * 64) 16 else 0x80.toByte() })
        }
    }.toByteArray()
}
