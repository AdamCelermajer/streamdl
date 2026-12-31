package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.player.SubtitleFile
import dev.streamdl.app.player.subtitleText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Gets subtitle files itself instead of leaving that to mpv: it would send the headers of the
 * stream, which can be credentials, to the server of the subtitles, too.
 */
internal object SubtitleFetch {
    init {
        // What an app that was cut off has left behind.
        Folders.cache.resolve("subtitles").listFiles()?.forEach(File::delete)
    }

    /** What stands in a file ([subtitleText]). */
    var text: suspend (url: String, lang: String) -> String? = ::subtitleText

    /** [file] on this computer. Null: it was not to be had. */
    suspend fun get(file: SubtitleFile): File? = withContext(Dispatchers.IO) {
        val text = text(file.url, file.lang) ?: return@withContext null
        try {
            val folder = Folders.cache.resolve("subtitles").apply { mkdirs() }
            File.createTempFile("subtitles", ".sub", folder).apply { writeText(text) }
        } catch (e: IOException) {
            null
        }
    }
}
