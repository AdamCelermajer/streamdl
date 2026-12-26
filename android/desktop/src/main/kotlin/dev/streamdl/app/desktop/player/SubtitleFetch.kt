package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Folders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.GzipSource
import okio.buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Gets subtitle files itself instead of leaving that to mpv: it would send the headers of the
 * stream, which can be credentials, to the server of the subtitles, too.
 */
internal object SubtitleFetch {
    private const val MAX_BYTES = 10L * 1024 * 1024

    init {
        // What an app that was cut off has left behind.
        Folders.cache.resolve("subtitles").listFiles()?.forEach(File::delete)
    }

    private val http by lazy {
        OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followSslRedirects(false).build()
    }

    /** The file behind [url], on this computer. Null: it was not to be had. */
    suspend fun get(url: String): File? = try {
        runInterruptible(Dispatchers.IO) {
            http.newCall(Request.Builder().url(url).build()).execute().use { answer ->
                val body = answer.body
                if (!answer.isSuccessful || body == null) return@use null
                val source = body.source()
                val zipped = source.request(2) && source.buffer[0] == 0x1f.toByte() && source.buffer[1] == 0x8b.toByte()
                val bytes = Buffer()
                val from = if (zipped) GzipSource(source).buffer() else source
                while (from.read(bytes, 64 * 1024) != -1L) if (bytes.size > MAX_BYTES) return@use null
                val folder = Folders.cache.resolve("subtitles").apply { mkdirs() }
                File.createTempFile("subtitles", ".sub", folder).apply { writeBytes(bytes.readByteArray()) }
            }
        }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
