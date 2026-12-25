package dev.streamdl.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Many links lead to the file over one or more other servers, and a video is asked for in several
 * pieces: at its start (its index is often at the end) and at every jump. The way is gone once; the
 * other pieces are asked for where it ended. Only pieces from the middle of a file: a playlist, and
 * a video that is opened anew, always go by their own link. When the server at the end of the way
 * does not send the piece (any more), the link is asked again.
 */
@OptIn(UnstableApi::class)
internal class DirectFactory(private val http: HttpDataSource.Factory) : DataSource.Factory {
    /** Link -> where it ended. */
    private val ends = ConcurrentHashMap<Uri, Uri>()

    override fun createDataSource(): DataSource = DirectSource(http.createDataSource(), ends)
}

@OptIn(UnstableApi::class)
private class DirectSource(private val source: HttpDataSource, private val ends: MutableMap<Uri, Uri>) : DataSource by source {
    override fun open(dataSpec: DataSpec): Long {
        val end = if (dataSpec.position > 0) ends[dataSpec.uri] else null
        if (end != null) {
            try {
                val length = source.open(dataSpec.withUri(end))
                if (source.responseCode == PARTIAL) return length
            } catch (e: IOException) {
                // The player does not want it any more: not an answer of the server.
                if (e is InterruptedIOException && e !is SocketTimeoutException) throw e
                if (e.cause is InterruptedIOException && e.cause !is SocketTimeoutException) throw e
            }
            ends.remove(dataSpec.uri)
            runCatching { source.close() }
        }
        val length = source.open(dataSpec)
        source.uri?.let { if (it != dataSpec.uri) ends[dataSpec.uri] = it }
        return length
    }

    // (The default methods of the interface are not delegated.)
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    private companion object {
        const val PARTIAL = 206
    }
}
