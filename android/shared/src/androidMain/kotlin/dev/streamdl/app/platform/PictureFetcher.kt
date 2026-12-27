package dev.streamdl.app.platform

import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.NetworkFetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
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
fun pictureFetcher(): NetworkFetcher.Factory =
    OkHttpNetworkFetcherFactory(
        callFactory = { client },
        // The backdrop stands in for every episode without a picture: asked for once, not once each.
        concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() },
    )

private val client by lazy {
    OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = PICTURES_PER_HOST }).addInterceptor(LastServers).addInterceptor(SizeLimit).build()
}

/** Servers close a connection that was not used for a minute or two. */
private const val IDLE_NS = 60_000_000_000L

/** Where the last pictures came from. */
private object LastServers : Interceptor {
    @Volatile
    var used = System.nanoTime() - IDLE_NS

    @Volatile
    var last: List<HttpUrl> = emptyList()

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        used = System.nanoTime()
        // (Also the one it was sent on to.)
        val servers = listOf(response.request.url, chain.request().url).map { it.resolve("/")!! }
        if (!last.containsAll(servers)) last = (servers + last).distinct().take(2)
        return response
    }
}

/**
 * Connects to the servers of the pictures [addresses], or to those of the last ones, when that was a while ago: the
 * next picture need not wait for it. Blocking.
 */
fun connectForPictures(addresses: List<String> = emptyList()) {
    if (System.nanoTime() - LastServers.used < IDLE_NS) return
    // One that broke while the app was away would be tried until its time is up.
    client.connectionPool.evictAll()
    val servers = addresses.mapNotNull { it.toHttpUrlOrNull()?.resolve("/") }.distinct().take(2).ifEmpty { LastServers.last }
    servers.forEach { client.newCall(Request.Builder().url(it).head().build()).enqueue(Forgotten) }
}

private object Forgotten : Callback {
    override fun onFailure(call: Call, e: IOException) = Unit
    override fun onResponse(call: Call, response: Response) = response.close()
}

private object SizeLimit : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        if (body.contentLength() > PICTURE_MAX_BYTES) {
            response.close()
            throw IOException("picture too large")
        }
        // The server does not have to say how long it is.
        val counted = object : ForwardingSource(body.source()) {
            private var read = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = super.read(sink, byteCount)
                if (n > 0) read += n
                if (read > PICTURE_MAX_BYTES) throw IOException("picture too large")
                return n
            }
        }
        return response.newBuilder().body(counted.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }
}
