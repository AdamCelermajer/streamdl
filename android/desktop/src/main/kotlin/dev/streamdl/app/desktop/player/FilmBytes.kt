package dev.streamdl.app.desktop.player

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.player.isManifest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The bytes of a film from the net go from the core straight into mpv (`rust/bridge/src/play`), which opens it as
 * "streamdl://<number>". The core asks for the film as soon as it has a number, keeps its connections for the next jump,
 * and sends a header that can be a secret to the link's own server only.
 */
internal object FilmBytes {
    @Suppress("FunctionName")
    private interface Core : Library {
        fun streamdl_film(url: String, headers: String): Long
        fun streamdl_is_playlist(film: Long): Byte
        fun streamdl_stop(film: Long)
    }

    private val name get() = Folders.library("stremio_bridge")

    /** null: there is no core (the app runs with sample data). */
    private val core: Core? by lazy {
        try {
            Native.load(name, Core::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
        } catch (e: UnsatisfiedLinkError) {
            null
        }
    }

    /** What mpv calls to open such an address. */
    val opener: Pointer? get() = core?.let { NativeLibrary.getInstance(name).getFunction("streamdl_open") }

    fun address(film: Long) = "streamdl://$film"

    private class Asked(val url: String, val headers: List<Pair<String, String>>, val film: Long)

    private var asked: Asked? = null

    /** The film will be opened in a moment ([open]): its server is asked for it while the player is being made. Window's thread. */
    fun ask(url: String, headers: List<Pair<String, String>>) {
        forget()
        asked = Asked(url, headers, open(url, headers))
    }

    /** What was asked for and not opened is not needed. */
    fun forget() {
        asked?.let { stop(it.film) }
        asked = null
    }

    /** The number of the film at [url]; 0: mpv has to read it by itself, as it does playlists. */
    fun open(url: String, headers: List<Pair<String, String>>): Long {
        asked?.takeIf { it.url == url && it.headers == headers }?.let {
            asked = null
            return it.film
        }
        val path = url.toHttpUrlOrNull()?.encodedPath ?: return 0
        if (isManifest(path, null)) return 0
        return core?.streamdl_film(url, headers.joinToString("") { (name, value) -> "$name: $value\n" }) ?: 0
    }

    /** What was opened turned out to be a playlist, or its server an unusual one: mpv has to read it by itself. */
    fun isPlaylist(film: Long): Boolean = film != 0L && core?.streamdl_is_playlist(film) == 1.toByte()

    /** Nobody waits for it any more. */
    fun stop(film: Long) {
        if (film != 0L) core?.streamdl_stop(film)
    }
}
