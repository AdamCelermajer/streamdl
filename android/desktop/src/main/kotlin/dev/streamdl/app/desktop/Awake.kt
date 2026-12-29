package dev.streamdl.app.desktop

import dev.streamdl.app.desktop.linux.DBus
import dev.streamdl.app.desktop.linux.StayAwake
import java.util.concurrent.Executors

/** Keeps the computer from going to sleep while there is something to do, and its screen on while a video plays. */
internal object Awake {
    private data class Wanted(val downloading: Boolean = false, val watching: Boolean = false)

    // (Windows wants the same thread each time. A daemon: with the process, everything is let go.)
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "awake").apply { isDaemon = true } }
    private var wanted = Wanted()

    fun downloading(on: Boolean) = change { it.copy(downloading = on) }
    fun watching(on: Boolean) = change { it.copy(watching = on) }

    @Synchronized
    private fun change(to: (Wanted) -> Wanted) {
        val now = to(wanted)
        if (now == wanted) return
        wanted = now
        worker.execute { runCatching { apply(now) } }
    }

    /** What macOS gave for the wish that holds now. */
    private var held: Int? = null
    private val linux by lazy { DBus.session()?.let(::StayAwake) }

    private fun apply(now: Wanted) {
        when (Os.current) {
            Os.WINDOWS -> Windows.stayAwake(system = now.downloading, screen = now.watching)
            Os.MAC -> {
                val before = held
                held = if (now.downloading || now.watching) Mac.stayAwake(screen = now.watching) else null
                before?.let(Mac::release)
            }
            Os.LINUX -> linux?.change(system = now.downloading, screen = now.watching)
        }
    }
}
