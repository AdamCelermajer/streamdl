package dev.streamdl.app.desktop.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A web server on this computer. [answer] gets the path and how often that was asked for before. */
internal class SmallServer(private val answer: (String, Int) -> Reply) : AutoCloseable {
    class Reply(val body: ByteArray = ByteArray(0), val type: String = "application/octet-stream", val to: String? = null, val ranges: Boolean = true)

    /** The paths asked for with an X-Token. */
    val told = CopyOnWriteArrayList<String>()
    val asked = CopyOnWriteArrayList<String>()
    private val times = ConcurrentHashMap<String, Int>()
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = threads
        createContext("/") { exchange -> exchange.use(::on) }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"

    private fun on(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        asked += path
        if (exchange.requestHeaders.getFirst("X-Token") != null) told += path
        val reply = answer(path, (times.merge(path, 1, Int::plus) ?: 1) - 1)
        exchange.responseHeaders["Content-Type"] = reply.type
        if (reply.to != null) {
            exchange.responseHeaders["Location"] = reply.to
            return exchange.sendResponseHeaders(302, -1)
        }
        val from = exchange.requestHeaders.getFirst("Range")?.takeIf { reply.ranges }?.substringAfter('=')?.substringBefore('-')?.toInt()
        if (from != null) exchange.responseHeaders["Content-Range"] = "bytes $from-${reply.body.size - 1}/${reply.body.size}"
        val body = reply.body.copyOfRange(from ?: 0, reply.body.size)
        exchange.sendResponseHeaders(if (from == null) 200 else 206, body.size.toLong())
        // (Not all at once: what is not asked for yet is not there.)
        body.asList().chunked(SLICE).forEach { slice ->
            exchange.responseBody.write(slice.toByteArray())
            if (!reply.ranges) Thread.sleep(20)
        }
    }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }

    companion object {
        private const val SLICE = 16 * 1024

        /** Silence of so many seconds, 8 kB each. */
        fun wav(seconds: Int): ByteArray {
            val size = seconds * 8000
            return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                putInt(8000).putInt(8000).putShort(1).putShort(8).put("data".toByteArray()).putInt(size)
                while (hasRemaining()) put(0x80.toByte())
            }.array()
        }
    }
}
