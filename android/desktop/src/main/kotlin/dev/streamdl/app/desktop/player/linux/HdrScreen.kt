package dev.streamdl.app.desktop.player.linux

import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

/** A screen as Wayland tells of it. [hdr]: it is in its HDR mode now. */
internal data class WaylandScreen(val name: String, val x: Int, val y: Int, val hdr: Boolean)

/**
 * Asks Wayland which screens are in HDR mode (its protocol for colours, which GNOME and KDE speak since 2025). A few questions
 * over its socket, without a window and without a library. Empty: no Wayland, or one that does not say.
 */
internal object HdrScreen {
    fun all(): List<WaylandScreen> = runCatching {
        val name = System.getenv("WAYLAND_DISPLAY")?.takeIf { it.isNotBlank() } ?: return emptyList()
        val socket = if (name.startsWith("/")) File(name) else File(System.getenv("XDG_RUNTIME_DIR") ?: return emptyList(), name)
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            channel.connect(UnixDomainSocketAddress.of(socket.path))
            channel.configureBlocking(false)
            Talk(channel).screens()
        }
    }.getOrDefault(emptyList())

    /**
     * The one of [screens] that the app's window is on. Java counts in other points than Wayland where a screen is scaled, but
     * both have the screens in the same order. Null: it is not known which.
     */
    fun of(screens: List<WaylandScreen>, places: List<Pair<Int, Int>>, mine: Pair<Int, Int>): WaylandScreen? {
        if (screens.size != places.size) return null
        val order = compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second }
        val index = places.sortedWith(order).indexOf(mine)
        return screens.sortedWith(compareBy({ it.x }, { it.y })).getOrNull(index)
    }

    /** (wayland.freedesktop.org/docs/html/ch04.html: whole messages of numbers, each to or from an object.) */
    private class Talk(private val channel: SocketChannel) {
        private class Screen(val id: Int) {
            var name = ""
            var x = 0
            var y = 0
            var transfer = 0
        }

        private val input = ByteBuffer.allocate(1 shl 16).order(ByteOrder.nativeOrder()).limit(0)
        private var last = 1
        private val until = System.nanoTime() + PATIENCE_NS
        private val selector = Selector.open().also { channel.register(it, SelectionKey.OP_READ) }

        /** What is done with the events of an object: which one, and its words. */
        private val events = HashMap<Int, (Int, ByteBuffer) -> Unit>()

        private fun object_(heard: (Int, ByteBuffer) -> Unit = { _, _ -> }) = (++last).also { events[it] = heard }

        fun screens(): List<WaylandScreen> {
            var colours = 0
            val screens = ArrayList<Screen>()
            events[DISPLAY] = { event, _ -> if (event == 0) throw IOException("Wayland refuses") }
            var registry = 0
            registry = object_ { event, words ->
                if (event != 0) return@object_
                val name = words.getInt()
                val face = text(words)
                val version = words.getInt()
                if (face == "wl_output") {
                    val screen = Screen(object_())
                    events[screen.id] = { what, said ->
                        if (what == 0) {
                            screen.x = said.getInt()
                            screen.y = said.getInt()
                        } else if (what == 4) screen.name = text(said)
                    }
                    screens += screen
                    send(registry, 0, name, face, minOf(version, 4), screen.id)
                } else if (face == "wp_color_manager_v1") {
                    colours = object_()
                    send(registry, 0, name, face, 1, colours)
                }
            }
            send(DISPLAY, 1, registry)
            roundTrip()
            roundTrip()
            if (colours == 0) return emptyList()
            for (screen in screens) {
                val output = object_()
                send(colours, 1, output, screen.id)
                var ready = false
                var failed = false
                val picture = object_ { event, _ -> if (event == 0) failed = true else ready = true }
                send(output, 1, picture)
                while (!ready && !failed) hear()
                if (failed) continue
                var done = false
                val about = object_ { event, words ->
                    if (event == 0) done = true
                    if (event == 5) screen.transfer = words.getInt()
                }
                send(picture, 1, about)
                while (!done) hear()
            }
            return screens.map { WaylandScreen(it.name, it.x, it.y, hdr = it.transfer == PQ || it.transfer == HLG) }
        }

        private fun roundTrip() {
            var done = false
            val answer = object_ { _, _ -> done = true }
            send(DISPLAY, 0, answer)
            while (!done) hear()
        }

        private fun text(words: ByteBuffer): String {
            val bytes = ByteArray(words.getInt()).also(words::get)
            words.position((words.position() + 3) / 4 * 4)
            return bytes.decodeToString().trimEnd('\u0000')
        }

        private fun send(to: Int, request: Int, vararg words: Any) {
            val out = ByteBuffer.allocate(512).order(ByteOrder.nativeOrder()).position(8)
            for (word in words) if (word is Int) out.putInt(word) else (word as String).encodeToByteArray().let {
                out.putInt(it.size + 1).put(it).put(0)
                while (out.position() % 4 != 0) out.put(0)
            }
            out.putInt(0, to).putInt(4, (out.position() shl 16) or request).flip()
            while (out.hasRemaining()) channel.write(out)
        }

        private fun hear() {
            while (input.remaining() < 8 || input.remaining() < size()) {
                input.compact()
                val left = (until - System.nanoTime()) / 1_000_000
                if (left <= 0) throw IOException("Wayland does not answer")
                selector.select(left)
                selector.selectedKeys().clear()
                if (channel.read(input) < 0) throw IOException("Wayland is gone")
                input.flip()
            }
            val begin = input.position()
            val size = size()
            if (size < 8) throw IOException("not a message")
            val words = ByteBuffer.wrap(input.array(), begin + 8, size - 8).slice().order(ByteOrder.nativeOrder())
            events[input.getInt(begin)]?.invoke(input.getInt(begin + 4) and 0xFFFF, words)
            input.position(begin + size)
        }

        private fun size() = input.getInt(input.position() + 4) ushr 16
    }

    private const val DISPLAY = 1
    private const val PATIENCE_NS = 1_000_000_000L

    // How brightness is written, in that protocol.
    private const val PQ = 11
    private const val HLG = 13
}
