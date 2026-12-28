package dev.streamdl.app.player

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import dev.streamdl.app.data.Connectivity
import dev.streamdl.app.platform.HomeNetwork
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A film that is likely to be played next is asked for before that: when it is, its server has been found and its first part and
 * its index are there. One at a time, and not for long: the server keeps a connection for it. Never where bytes cost money.
 */
internal object WarmFilms {
    private const val KEEP_MS = 45_000L
    private val place = WarmPlace()

    /** Asks for the film at [url], which is known to be one, not a broadcast. Another one that waits here makes room for it. */
    fun warm(context: Context, url: String, headers: Map<String, String>, keepMs: Long = KEEP_MS) {
        val network = Connectivity.state(context)
        if (!network.online || network.metered || HomeNetwork.closed(url)) return
        val link = filmLink(url, sanitizeHeaders(headers)) ?: return
        val memory = MemoryWatch(context)
        place.put(link, keepMs, memory::close) { newReader(context, link) }
    }

    /** What was asked for is not wanted any more. */
    fun cool() = place.empty()

    /** The film behind [link], if it waits here: it belongs to the player now. Another one goes: a server may allow one at a time. */
    fun take(link: FilmLink): FilmReader? = place.take(link)

    /** Who needs the memory more than a film nobody has asked for gets it. */
    private class MemoryWatch(context: Context) : ComponentCallbacks2 {
        private val app = context.applicationContext

        init {
            app.registerComponentCallbacks(this)
        }

        fun close() = app.unregisterComponentCallbacks(this)

        @Suppress("DEPRECATION")
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) cool()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = cool()
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }
}

/** The one place of [WarmFilms]. Any thread; nobody waits here. */
internal class WarmPlace {
    private class Waiting(val link: FilmLink, val reader: FilmReader, var untilMs: Long) {
        val over = CountDownLatch(1)
        var taken = false
    }

    private var waiting: Waiting? = null

    /** The film [make] makes for [link] waits for [keepMs]. It may be there already: then only that begins anew. [left]: called when it is gone from here. */
    fun put(link: FilmLink, keepMs: Long, left: () -> Unit = {}, make: () -> FilmReader) {
        val film = synchronized(this) {
            waiting?.takeIf { it.link == link }?.let {
                it.untilMs = maxOf(it.untilMs, now() + keepMs)
                return left()
            }
            empty()
            Waiting(link, make(), now() + keepMs).also { waiting = it }
        }
        // Asked for and closed on a thread of its own: neither is for the one that draws.
        thread(name = "StreamDL:warm") {
            film.reader.warm()
            while (true) {
                val more = synchronized(this) { film.untilMs } - now()
                if (more <= 0 || film.over.await(more, TimeUnit.MILLISECONDS)) break
            }
            val taken = synchronized(this) {
                if (waiting === film) waiting = null
                film.taken
            }
            left()
            if (!taken) film.reader.close(forGood = true)
        }
    }

    fun take(link: FilmLink): FilmReader? = synchronized(this) {
        val film = waiting?.takeIf { it.link == link }
        film?.taken = true
        empty()
        film?.reader
    }

    fun empty() = synchronized(this) {
        waiting?.over?.countDown()
        waiting = null
    }

    private fun now() = System.nanoTime() / 1_000_000
}
