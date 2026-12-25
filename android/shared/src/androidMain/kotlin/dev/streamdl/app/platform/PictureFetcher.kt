package dev.streamdl.app.platform

import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.NetworkFetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Dispatcher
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

/** A screen of posters comes from one server: with OkHttp's own limit of 5 they came in three or four rounds. */
private const val PICTURES_PER_HOST = 16

/**
 * Coil's downloads, with a limit: the address of a picture comes from an addon, and what is there
 * can be anything. A picture that is larger fails, and its place shows what it shows without one.
 */
@OptIn(ExperimentalCoilApi::class)
fun pictureFetcher(maxBytes: Long = PICTURE_MAX_BYTES): NetworkFetcher.Factory =
    OkHttpNetworkFetcherFactory(
        callFactory = { OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = PICTURES_PER_HOST }).addInterceptor(SizeLimit(maxBytes)).build() },
        // The backdrop stands in for every episode without a picture: asked for once, not once each.
        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
    )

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
