package dev.streamdl.app.desktop.player

import dev.streamdl.app.player.addonHeadersGoTo
import dev.streamdl.app.player.isManifest
import dev.streamdl.app.player.isSecretHeader
import dev.streamdl.app.player.playlistLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * mpv sends the headers of an addon to every server a stream leads to. Where one of them can be a
 * credential, this follows the link first and finds out who would get it ([addonHeadersGoTo]).
 */
internal object SecretHeaders {
    class Link(val url: String, val headers: List<Pair<String, String>>)

    private const val MAX_REDIRECTS = 10
    private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024

    private val http by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).followRedirects(false).build() }

    /** What mpv may open in the place of [url]. */
    suspend fun check(url: String, headers: List<Pair<String, String>>): Link {
        val harmless = headers.filterNot { isSecretHeader(it.first) }
        val first = url.toHttpUrlOrNull() ?: return Link(url, harmless)
        return try {
            runInterruptible(Dispatchers.IO) { follow(first, headers, harmless) }
        } catch (e: IOException) {
            Link(url, harmless)
        }
    }

    private fun follow(first: HttpUrl, all: List<Pair<String, String>>, harmless: List<Pair<String, String>>): Link {
        fun allowed(to: HttpUrl) = addonHeadersGoTo(first.scheme, first.host, first.port, to.scheme, to.host, to.port)
        var at = first
        repeat(MAX_REDIRECTS) {
            val headers = if (allowed(at)) all else harmless
            ask(at, headers).use { answer ->
                val next = if (answer.isRedirect) answer.header("Location")?.let(at::resolve) else null
                if (next != null) {
                    at = next
                    return@repeat
                }
                val only = headers === harmless || !answer.isSuccessful || !isManifest(at.encodedPath, answer.header("Content-Type")) || staysHere(at, answer, headers, ::allowed)
                return Link(at.toString(), if (only) headers else harmless)
            }
        }
        return Link(at.toString(), harmless)
    }

    /** Whether an HLS playlist, and the first one it links to, name no server but those that may know. */
    private fun staysHere(at: HttpUrl, answer: Response, headers: List<Pair<String, String>>, allowed: (HttpUrl) -> Boolean, deeper: Boolean = true): Boolean {
        val text = answer.peekBody(MAX_PLAYLIST_BYTES).string()
        if (!text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U")) return false
        val links = playlistLinks(text).mapNotNull(at::resolve)
        if (!links.all(allowed)) return false
        val inner = links.firstOrNull { deeper && isManifest(it.encodedPath, null) } ?: return true
        return ask(inner, headers).use { it.isSuccessful && staysHere(inner, it, headers, allowed, deeper = false) }
    }

    private fun ask(url: HttpUrl, headers: List<Pair<String, String>>): Response {
        val request = Request.Builder().url(url).header("Range", "bytes=0-")
        // (A value need not be ASCII.)
        val with = okhttp3.Headers.Builder()
        for ((name, value) in headers) with.addUnsafeNonAscii(name, value)
        for ((name, value) in with.build()) if (!name.equals("Range", ignoreCase = true)) request.header(name, value)
        return http.newCall(request.build()).execute()
    }
}
