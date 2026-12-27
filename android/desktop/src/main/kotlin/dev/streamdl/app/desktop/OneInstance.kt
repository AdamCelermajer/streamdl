package dev.streamdl.app.desktop

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlin.concurrent.thread

/**
 * The app runs once for each user: two would write to the same files. A second start hands its link
 * to the first one, which comes to the front.
 *
 * Who has the lock on a file (the system takes it back however the app ends) is the first one, and
 * listens on an address only this computer can reach. Where, and the word that a caller has to know,
 * is in a file beside the lock.
 */
internal class OneInstance(folder: File) {
    private val lockFile = File(folder, "running.lock")
    private val whereFile = File(folder, "running")
    private var lock: FileLock? = null

    @Volatile
    private var server: ServerSocket? = null

    /**
     * True: this is the first one, and [onStart] is called (on another thread) with what a later
     * start was given. False: it was handed over, and this process has nothing left to do.
     */
    fun claim(argument: String?, onStart: (String?) -> Unit): Boolean {
        // (The first one can be starting, or be busy with ending: then this one takes its place.)
        repeat(WAIT_MS / LOOK_MS) {
            if (tryLock()) {
                listen(onStart)
                return true
            }
            if (handOver(argument)) return false
            Thread.sleep(LOOK_MS.toLong())
        }
        return false
    }

    /** Asks the first one, if there is one, to end itself, and waits until it has. */
    fun endOther() {
        repeat(END_MS / LOOK_MS) {
            if (tryLock()) return
            handOver(QUIT)
            Thread.sleep(LOOK_MS.toLong())
        }
    }

    private fun tryLock(): Boolean {
        lockFile.parentFile.mkdirs()
        val channel = FileChannel.open(lockFile.toPath(), CREATE, WRITE)
        lock = runCatching { channel.tryLock() }.getOrNull()
        if (lock == null) channel.close()
        return lock != null
    }

    private fun listen(onStart: (String?) -> Unit) {
        val server = runCatching { ServerSocket(0, 5, InetAddress.getLoopbackAddress()) }.getOrNull() ?: return
        this.server = server
        val word = UUID.randomUUID().toString()
        whereFile.writeText("${server.localPort} $word ${ProcessHandle.current().pid()}")
        thread(name = "one-instance", isDaemon = true) {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { caller ->
                        caller.soTimeout = ANSWER_MS
                        val said = DataInputStream(caller.getInputStream())
                        if (said.readUTF() == word) {
                            val argument = said.readUTF()
                            DataOutputStream(caller.getOutputStream()).writeBoolean(true)
                            onStart(argument.ifEmpty { null })
                        }
                    }
                }
            }
        }
    }

    /** The app is about to end: a start that comes now waits for that, and is the first one then. */
    fun close() {
        runCatching { server?.close() }
    }

    private fun handOver(argument: String?): Boolean = runCatching {
        val (port, word, process) = whereFile.readText().split(' ')
        if (Os.current == Os.WINDOWS) Windows.letComeForward(process.toLong())
        Socket().use { first ->
            first.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port.toInt()), ANSWER_MS)
            first.soTimeout = ANSWER_MS
            DataOutputStream(first.getOutputStream()).run {
                writeUTF(word)
                writeUTF(argument.orEmpty())
            }
            DataInputStream(first.getInputStream()).readBoolean()
        }
    }.getOrDefault(false)

    companion object {
        /** `StreamDL.exe --quit`, from the installer: whatever runs ends as it does from its menu. */
        const val QUIT = "--quit"

        /** Longer than an app that hangs is given (main). */
        private const val END_MS = 15_000
        private const val WAIT_MS = 10_000
        private const val LOOK_MS = 250
        private const val ANSWER_MS = 2_000
    }
}
