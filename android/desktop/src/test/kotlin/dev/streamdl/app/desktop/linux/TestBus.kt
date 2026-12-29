package dev.streamdl.app.desktop.linux

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A bus of its own, with the real program for it: the app is at one end, and the desktop, as the tests play it, at the other. Null
 * where there is no such program (any system but Linux).
 */
internal class TestBus private constructor(private val process: Process, private val folder: File) : AutoCloseable {
    private val address = "unix:path=$folder/bus"
    val app = DBus(address)
    val desktop = DBus(address)

    /** What was asked of the desktop: "Interface.Method" and the words. */
    val asked = CopyOnWriteArrayList<Pair<String, List<Any>>>()

    fun play(name: String, vararg paths: String, answers: (what: String, words: List<Any>) -> Pair<String, List<Any>>?) {
        for (path in paths) desktop.offer(path) { face, method, words ->
            asked += "$face.$method" to words
            answers("$face.$method", words)
        }
        check(desktop.takeName(name))
    }

    override fun close() {
        app.close()
        desktop.close()
        process.destroy()
        process.waitFor()
        folder.deleteRecursively()
    }

    companion object {
        fun start(): TestBus? {
            if (!System.getProperty("os.name").startsWith("Linux")) return null
            val folder = Files.createTempDirectory("bus").toFile()
            val process = ProcessBuilder("dbus-daemon", "--session", "--nofork", "--nopidfile", "--address=unix:path=$folder/bus").redirectErrorStream(true).start()
            repeat(100) { if (!File(folder, "bus").exists()) Thread.sleep(20) }
            return TestBus(process, folder)
        }

        /** Until [what] holds: others answer when they want to. */
        fun until(what: () -> Boolean) {
            repeat(150) { if (what()) return else Thread.sleep(20) }
            throw AssertionError("it did not happen")
        }
    }
}
