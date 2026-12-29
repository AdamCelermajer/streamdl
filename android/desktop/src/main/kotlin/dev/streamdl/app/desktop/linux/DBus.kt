package dev.streamdl.app.desktop.linux

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A value whose type travels with it (D-Bus: `v`). */
internal data class Variant(val type: String, val value: Any)

/** The other side said no, for the reason [name] (`org.freedesktop.DBus.Error...`). */
internal class DBusError(val name: String, text: String) : IOException("$name: $text")

/**
 * The programs of a Linux desktop talk with each other over this bus: as much of its protocol
 * (dbus.freedesktop.org/doc/dbus-specification.html) as this app needs, and no library for it. Blocks its caller: never on the
 * window's thread.
 *
 * Kotlin's side of the types: `y` Byte, `b` Boolean, `n q i` Int, `u x t` Long, `d` Double, `s o g` String, `v` [Variant],
 * `ay` ByteArray, other arrays List, `a{..}` Map, `(..)` List.
 */
internal class DBus(address: String) : AutoCloseable {
    /** Somebody calls the app: the answer's types and values. Null: there is nothing of that name. */
    fun interface Answers {
        fun call(face: String, method: String, words: List<Any>): Pair<String, List<Any>>?
    }

    private class Message(val type: Int, val serial: Int, val fields: Map<Int, Any>, val body: List<Any>) {
        fun text(field: Int) = fields[field] as? String
    }

    private class Listener(val path: String?, val face: String, val signal: String, val heard: (List<Any>) -> Unit)

    private val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
    private val serials = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<Message>>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val objects = ConcurrentHashMap<String, Answers>()

    /** What others ask or tell is worked on here, so that it may ask something itself. */
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "dbus-work").apply { isDaemon = true } }

    @Volatile
    var isOpen = true
        private set

    /** This connection's own name, as `:1.42`. */
    val ownName: String

    init {
        try {
            channel.connect(UnixDomainSocketAddress.of(pathOf(address) ?: throw IOException("no address of a bus")))
            val me = Files.getAttribute(Path.of("/proc/self"), "unix:uid").toString().encodeToByteArray().toHexString()
            send(ByteBuffer.wrap("\u0000AUTH EXTERNAL $me\r\n".encodeToByteArray()))
            if (!line().startsWith("OK ")) throw IOException("the bus does not know this user")
            send(ByteBuffer.wrap("BEGIN\r\n".encodeToByteArray()))
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
        Thread(::read, "dbus").apply { isDaemon = true }.start()
        ownName = call(BUS, "/org/freedesktop/DBus", BUS, "Hello").first() as String
    }

    /** Asks [to]; [types] are those of [words]. Throws [DBusError], or another [IOException]. */
    fun call(to: String, path: String, face: String, method: String, types: String = "", vararg words: Any, waitMs: Long = WAIT_MS): List<Any> {
        val serial = serials.incrementAndGet()
        val answer = CompletableFuture<Message>()
        waiting[serial] = answer
        try {
            if (!isOpen) throw IOException("the bus is gone")
            write(CALL, serial, listOf(PATH to Variant("o", path), INTERFACE to Variant("s", face), MEMBER to Variant("s", method), DESTINATION to Variant("s", to)), types, words.asList())
            val said = answer.get(waitMs, TimeUnit.MILLISECONDS)
            if (said.type == ERROR) throw DBusError(said.text(ERROR_NAME).orEmpty(), said.body.firstOrNull() as? String ?: "")
            return said.body
        } catch (e: TimeoutException) {
            throw IOException("$to does not answer", e)
        } catch (e: ExecutionException) {
            throw IOException(e.cause ?: e)
        } finally {
            waiting.remove(serial)
        }
    }

    /** Calls [heard], on a thread of the bus, each time [signal] comes. Closed: no more. [path] null: from any object. */
    fun listen(path: String?, face: String, signal: String, heard: (List<Any>) -> Unit): AutoCloseable {
        val rule = "type='signal',interface='$face',member='$signal'" + if (path != null) ",path='$path'" else ""
        val listener = Listener(path, face, signal, heard)
        listeners += listener
        call(BUS, "/org/freedesktop/DBus", BUS, "AddMatch", "s", rule)
        return AutoCloseable {
            listeners -= listener
            runCatching { call(BUS, "/org/freedesktop/DBus", BUS, "RemoveMatch", "s", rule) }
        }
    }

    /** Tells everybody. */
    fun tell(path: String, face: String, signal: String, types: String, vararg words: Any) =
        write(SIGNAL, serials.incrementAndGet(), listOf(PATH to Variant("o", path), INTERFACE to Variant("s", face), MEMBER to Variant("s", signal)), types, words.asList())

    /** Others can call the object at [path]. */
    fun offer(path: String, answers: Answers) {
        objects[path] = answers
    }

    fun withdraw(path: String) {
        objects.remove(path)
    }

    /** The app is found under [name] from now on. False: somebody else has it. */
    fun takeName(name: String): Boolean = call(BUS, "/org/freedesktop/DBus", BUS, "RequestName", "su", name, 4L).first() == 1L

    fun leaveName(name: String) {
        call(BUS, "/org/freedesktop/DBus", BUS, "ReleaseName", "s", name)
    }

    /** Somebody has [name], or is started when he is asked. */
    fun has(name: String): Boolean = runCatching {
        call(BUS, "/org/freedesktop/DBus", BUS, "NameHasOwner", "s", name).first() == true ||
            (call(BUS, "/org/freedesktop/DBus", BUS, "ListActivatableNames").first() as List<*>).contains(name)
    }.getOrDefault(false)

    override fun close() {
        isOpen = false
        runCatching { channel.close() }
        worker.shutdown()
        waiting.values.forEach { it.completeExceptionally(IOException("the bus is gone")) }
    }

    // ---- Messages ------------------------------------------------------------------------------

    private fun read() {
        try {
            while (true) handle(message())
        } catch (e: Exception) {
            close()
        }
    }

    private fun handle(message: Message) {
        when (message.type) {
            ANSWER, ERROR -> (message.fields[REPLY_TO] as? Long)?.let { waiting[it.toInt()] }?.complete(message)
            SIGNAL -> for (one in listeners) {
                if (one.face == message.text(INTERFACE) && one.signal == message.text(MEMBER) && (one.path == null || one.path == message.text(PATH))) {
                    worker.execute { runCatching { one.heard(message.body) } }
                }
            }
            CALL -> worker.execute { runCatching { answer(message) } }
        }
    }

    private fun answer(asked: Message) {
        val answer = runCatching { objects[asked.text(PATH)]?.call(asked.text(INTERFACE).orEmpty(), asked.text(MEMBER).orEmpty(), asked.body) }.getOrNull()
        val to = listOf(DESTINATION to Variant("s", asked.text(SENDER) ?: return), REPLY_TO to Variant("u", asked.serial.toLong()))
        if (answer != null) write(ANSWER, serials.incrementAndGet(), to, answer.first, answer.second)
        else write(ERROR, serials.incrementAndGet(), to + (ERROR_NAME to Variant("s", "org.freedesktop.DBus.Error.UnknownMethod")), "s", listOf("no such method"))
    }

    private fun write(type: Int, serial: Int, fields: List<Pair<Int, Variant>>, types: String, words: List<Any>) {
        val body = Writer().apply { typesOf(types).forEachIndexed { i, one -> put(one, words[i]) } }.bytes()
        val all = if (types.isEmpty()) fields else fields + (TYPES to Variant("g", types))
        val head = Writer().apply {
            for (byte in listOf('l'.code, type, 0, 1)) put("y", byte.toByte())
            put("u", body.size.toLong())
            put("u", serial.toLong())
            put("a(yv)", all.map { (field, value) -> listOf(field.toByte(), value) })
            align(8)
        }.bytes()
        send(ByteBuffer.allocate(head.size + body.size).put(head).put(body).flip())
    }

    @Synchronized
    private fun send(bytes: ByteBuffer) {
        while (bytes.hasRemaining()) channel.write(bytes)
    }

    private fun message(): Message {
        val start = take(16)
        val order = if (start[0] == 'l'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val numbers = ByteBuffer.wrap(start).order(order)
        val (body, serial, fields) = listOf(numbers.getInt(4), numbers.getInt(8), numbers.getInt(12))
        if (body !in 0..MOST || fields !in 0..MOST) throw IOException("not a message")
        val padded = (fields + 7) / 8 * 8
        val rest = take(padded + body)
        // (Counted from the message's beginning, as the protocol does.)
        val head = Reader(ByteBuffer.wrap(start.copyOfRange(12, 16) + rest.copyOf(padded)).order(order), 4)
        val named = (head.get("a(yv)") as List<*>).associate { one -> (one as List<*>).let { (it[0] as Byte).toInt() to (it[1] as Variant).value } }
        val reader = Reader(ByteBuffer.wrap(rest, padded, body).slice().order(order), 0)
        return Message(start[1].toInt(), serial, named, typesOf(named[TYPES] as? String ?: "").map(reader::get))
    }

    private fun take(count: Int): ByteArray {
        val bytes = ByteBuffer.allocate(count)
        while (bytes.hasRemaining()) if (channel.read(bytes) < 0) throw EOFException()
        return bytes.array()
    }

    private fun line(): String = buildString { while (!endsWith("\r\n")) append(this@DBus.take(1)[0].toInt().toChar()) }

    /** [skipped]: bytes of the message before the first of [from]: all is aligned from its beginning. */
    private class Reader(private val from: ByteBuffer, private val skipped: Int) {
        private fun align(to: Int) {
            while ((from.position() + skipped) % to != 0) from.get()
        }

        private fun text(size: Int) = ByteArray(size).also(from::get).decodeToString().also { from.get() }

        fun get(type: String): Any {
            align(alignmentOf(type[0]))
            return when (type[0]) {
                'y' -> from.get()
                'b' -> from.getInt() != 0
                'n' -> from.getShort().toInt()
                'q' -> from.getShort().toInt() and 0xFFFF
                'i' -> from.getInt()
                'u', 'h' -> from.getInt().toLong() and 0xFFFF_FFFF
                'x', 't' -> from.getLong()
                'd' -> from.getDouble()
                's', 'o' -> text(from.getInt())
                'g' -> text(from.get().toInt() and 0xFF)
                'v' -> get("g").let { Variant(it as String, get(it)) }
                '(' -> typesOf(type.substring(1, type.length - 1)).map(::get)
                'a' -> array(type.substring(1))
                else -> throw IOException("unknown type")
            }
        }

        private fun array(type: String): Any {
            val size = from.getInt()
            align(alignmentOf(type[0]))
            if (size !in 0..from.remaining()) throw IOException("not a message")
            if (type == "y") return ByteArray(size).also(from::get)
            val end = from.position() + size
            if (type[0] != '{') return buildList { while (from.position() < end) add(get(type)) }
            val (key, value) = typesOf(type.substring(1, type.length - 1))
            return buildMap {
                while (from.position() < end) {
                    align(8)
                    put(this@Reader.get(key), this@Reader.get(value))
                }
            }
        }
    }

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun bytes(): ByteArray = out.toByteArray()

        fun align(to: Int) {
            while (out.size() % to != 0) out.write(0)
        }

        private fun number(value: Long, bytes: Int) = repeat(bytes) { out.write((value shr (8 * it)).toInt()) }

        fun put(type: String, value: Any) {
            align(alignmentOf(type[0]))
            when (type[0]) {
                'y' -> out.write((value as Number).toInt())
                'b' -> number(if (value as Boolean) 1 else 0, 4)
                'n', 'q' -> number((value as Number).toLong(), 2)
                'i', 'u' -> number((value as Number).toLong(), 4)
                'x', 't' -> number((value as Number).toLong(), 8)
                'd' -> number((value as Double).toRawBits(), 8)
                's', 'o' -> (value as String).encodeToByteArray().let {
                    number(it.size.toLong(), 4)
                    out.write(it)
                    out.write(0)
                }
                'g' -> (value as String).encodeToByteArray().let {
                    out.write(it.size)
                    out.write(it)
                    out.write(0)
                }
                'v' -> (value as Variant).let {
                    put("g", it.type)
                    put(it.type, it.value)
                }
                '(' -> typesOf(type.substring(1, type.length - 1)).forEachIndexed { i, one -> put(one, checkNotNull((value as List<*>)[i])) }
                'a' -> array(type.substring(1), value)
                else -> throw IOException("unknown type")
            }
        }

        private fun array(type: String, value: Any) {
            // Its size comes first, without what fills up to the first of it.
            val begin = out.size()
            val inside = Writer()
            val first = (begin + 4).let { it + (-it).mod(alignmentOf(type[0])) }
            // (Aligned as if it stood where it will stand.)
            repeat(first % 8) { inside.out.write(0) }
            when {
                value is ByteArray -> inside.out.write(value)
                type[0] == '{' -> typesOf(type.substring(1, type.length - 1)).let { (key, of) ->
                    for ((name, one) in value as Map<*, *>) {
                        inside.align(8)
                        inside.put(key, name!!)
                        inside.put(of, one!!)
                    }
                }
                else -> for (one in value as List<*>) inside.put(type, one!!)
            }
            val bytes = inside.bytes()
            number((bytes.size - first % 8).toLong(), 4)
            align(alignmentOf(type[0]))
            out.write(bytes, first % 8, bytes.size - first % 8)
        }
    }

    companion object {
        private const val BUS = "org.freedesktop.DBus"
        private const val WAIT_MS = 5_000L
        private const val MOST = 16 shl 20

        private const val CALL = 1
        private const val ANSWER = 2
        private const val ERROR = 3
        private const val SIGNAL = 4

        // The fields of a message's head.
        private const val PATH = 1
        private const val INTERFACE = 2
        private const val MEMBER = 3
        private const val ERROR_NAME = 4
        private const val REPLY_TO = 5
        private const val DESTINATION = 6
        private const val SENDER = 7
        private const val TYPES = 8

        private fun alignmentOf(type: Char) = when (type) {
            'y', 'g', 'v' -> 1
            'n', 'q' -> 2
            'x', 't', 'd', '(', '{' -> 8
            else -> 4
        }

        /** "sa{sv}u" -> "s", "a{sv}", "u". */
        internal fun typesOf(types: String): List<String> = buildList {
            var at = 0
            while (at < types.length) {
                var end = at
                while (types[end] == 'a') end++
                if (types[end] in "({") {
                    var open = 0
                    do {
                        if (types[end] in "({") open++ else if (types[end] in ")}") open--
                        end++
                    } while (open > 0)
                } else end++
                add(types.substring(at, end))
                at = end
            }
        }

        /** The socket in an address like `unix:path=/run/user/1000/bus,guid=...`. (Java does not know the ones without a file.) */
        internal fun pathOf(address: String): String? = address.split(';').firstNotNullOfOrNull { one ->
            one.takeIf { it.startsWith("unix:") }?.removePrefix("unix:")?.split(',')?.firstOrNull { it.startsWith("path=") }?.removePrefix("path=")
                ?.replace(Regex("%([0-9a-fA-F]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }
        }

        private var shared: DBus? = null

        /** The bus of this user's session. Null: there is none. */
        @Synchronized
        fun session(): DBus? {
            shared?.takeIf { it.isOpen }?.let { return it }
            val address = System.getenv("DBUS_SESSION_BUS_ADDRESS")?.takeIf { it.isNotBlank() }
                ?: System.getenv("XDG_RUNTIME_DIR")?.let { "unix:path=$it/bus" }?.takeIf { File(it.removePrefix("unix:path=")).exists() } ?: return null
            return runCatching { DBus(address) }.getOrNull().also { shared = it }
        }
    }
}
