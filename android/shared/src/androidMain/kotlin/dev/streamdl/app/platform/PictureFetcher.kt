package dev.streamdl.app.platform

import coil3.network.NetworkFetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.IOException
import okio.buffer

/** More than any poster or logo has. */
private const val PICTURE_MAX_BYTES = 20L * 1024 * 1024

/**
 * Coil's downloads, with a limit: the address of a picture comes from an addon, and what is there
 * can be anything. A picture that is larger fails, and its place shows what it shows without one.
 */
fun pictureFetcher(maxBytes: Long = PICTURE_MAX_BYTES): NetworkFetcher.Factory =
    OkHttpNetworkFetcherFactory(callFactory = { OkHttpClient.Builder().addInterceptor(SizeLimit(maxBytes)).build() })

private class SizeLimit(private val maxBytes: Long) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        if (body.contentLength() > maxBytes) {
            response.close()
            throw IOException("picture too large")
        }
        // The server does not have to say how long it is.
        val counted = object : ForwardingSource(body.source()) {
            private var read = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = super.read(sink, byteCount)
                if (n > 0) read += n
                if (read > maxBytes) throw IOException("picture too large")
                return n
            }
        }
        return response.newBuilder().body(counted.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }
}
