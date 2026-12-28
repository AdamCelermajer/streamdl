package dev.streamdl.app.desktop.player

import dev.streamdl.app.player.addonHeadersGoTo
import dev.streamdl.app.player.isManifest
import dev.streamdl.app.player.isSecretHeader
import dev.streamdl.app.player.playlistLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * mpv sends the headers of an addon to every server a stream leads to. Where one of them can be a
 * credential, this follows the link first and finds out who would get it ([addonHeadersGoTo]). What
 * was found out holds: with such headers mpv follows no redirect ([Mpv.open]).
 */
internal object SecretHeaders {
    class Link(val url: String, val headers: List<Pair<String, String>>)

    private const val MAX_REDIRECTS = 10
    private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
    private const val MAX_LISTS = 100

    private val http by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).followRedirects(false).build() }
    private val few = Dispatchers.IO.limitedParallelism(8)

    /** What mpv may open in the place of [url]. (Whatever goes wrong here: mpv tries it without the secret ones, and says how that went.) */
    suspend fun check(url: String, headers: List<Pair<String, String>>): Link {
        val harmless = headers.filterNot { isSecretHeader(it.first) }
        val first = url.toHttpUrlOrNull() ?: return Link(url, harmless)
        return try {
            follow(first, headers, harmless)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Link(url, harmless)
        }
    }

    private suspend fun follow(first: HttpUrl, all: List<Pair<String, String>>, harmless: List<Pair<String, String>>): Link {
        fun allowed(to: HttpUrl) = addonHeadersGoTo(first.scheme, first.host, first.port, to.scheme, to.host, to.port)
        var at = first
        repeat(MAX_REDIRECTS) {
            val headers = if (allowed(at)) all else harmless
            val answer = ask(at, headers)
            if (answer.next != null) {
                at = answer.next
                return@repeat
            }
            val only = headers === harmless || answer.text == null || isPlaylist(answer.text) && staysHere(at, answer.text, headers, ::allowed)
            return Link(at.toString(), if (only) headers else harmless)
        }
        return Link(at.toString(), harmless)
    }

    /**
     * Whether the HLS playlist [text], and all those it links to, name no server but those that may know, and none of them
     * sends on to another address. Of the pieces of the video ([pieces]) only the ends of the list are asked for.
     */
    private suspend fun staysHere(at: HttpUrl, text: String, headers: List<Pair<String, String>>, allowed: (HttpUrl) -> Boolean, pieces: Boolean = true): Boolean {
        val links = playlistLinks(text).mapNotNull(at::resolve)
        if (text.length >= MAX_PLAYLIST_BYTES || !links.all(allowed)) return false
        val lists = "#EXT-X-STREAM-INF" in text
        val inner = (if (lists) links else if (pieces) listOfNotNull(links.firstOrNull(), links.lastOrNull()) else emptyList()).distinct()
        if (inner.size > MAX_LISTS) return false
        return coroutineScope {
            inner.mapIndexed { i, link ->
                async {
                    val answer = ask(link, headers)
                    answer.next == null && (!lists || answer.text == null || !isPlaylist(answer.text) || staysHere(link, answer.text, headers, allowed, pieces = i == 0))
                }
            }.awaitAll().all { it }
        }
    }

    private fun isPlaylist(text: String) = text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U")

    /** [next]: where it sends on to; [text]: what it says, unless that is a video. */
    private class Answer(val next: HttpUrl?, val text: String?)

    private suspend fun ask(url: HttpUrl, headers: List<Pair<String, String>>): Answer = runInterruptible(few) {
        // (A value need not be ASCII.)
        val with = Headers.Builder().apply { for ((name, value) in headers) addUnsafeNonAscii(name, value) }.set("Range", "bytes=0-").build()
        http.newCall(Request.Builder().url(url).headers(with).build()).execute().use { answer ->
            val next = if (answer.isRedirect) answer.header("Location")?.let(url::resolve) else null
            val isText = next == null && answer.isSuccessful && (isManifest(url.encodedPath, answer.header("Content-Type")) || isText(answer.peekBody(512).bytes()))
            Answer(next, if (isText) answer.peekBody(MAX_PLAYLIST_BYTES).string() else null)
        }
    }

    private fun isText(start: ByteArray) = start.isNotEmpty() && start.none { it in 0..31 && it.toInt().toChar() !in "\t\n\r" }
}
