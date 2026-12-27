package dev.streamdl.app.ui.tv

import dev.streamdl.app.core.ioDispatcher
import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use

private const val DAY_MS = 24 * 60 * 60_000L

/** A picture may be another one by then. */
private const val DAYS = 30
private const val MOST = 500

/**
 * What was found in pictures, for the next start: to look for it, each has to be decoded once more. A line each, the newest
 * last: the picture's address as a digest (it may hold a key), the day, and numbers.
 */
internal class Kept(private val file: Path, private val today: Long = Clock.System.now().toEpochMilliseconds() / DAY_MS) {
    private val one = Mutex()
    private var lines: LinkedHashMap<String, String>? = null

    private fun digest(address: String) = address.encodeUtf8().md5().hex()

    /** Null: it was not looked at yet. */
    suspend fun get(address: String): List<String>? = one.withLock { read()[digest(address)] }?.split(' ')?.drop(1)

    suspend fun put(address: String, numbers: List<Any>) = one.withLock {
        val name = digest(address)
        val line = (listOf(today) + numbers).joinToString(" ")
        read()[name] = line
        withContext(ioDispatcher) { runCatching { FileSystem.SYSTEM.appendingSink(file).buffer().use { it.writeUtf8("$name $line\n") } } }
        Unit
    }

    private suspend fun read(): LinkedHashMap<String, String> = lines ?: withContext(ioDispatcher) {
        val text = runCatching { FileSystem.SYSTEM.read(file) { readUtf8() } }.getOrDefault("")
        val all = text.lines().dropLast(1)
        val good = all.map { it.split(' ', limit = 3) }.filter { it.size == 3 && today - (it[1].toLongOrNull() ?: 0) < DAYS }.takeLast(MOST)
        // (Also after a line that was cut off: the next one would go on in it.)
        if (all.size > 2 * MOST || !(text.isEmpty() || text.endsWith('\n'))) runCatching { FileSystem.SYSTEM.write(file) { good.forEach { writeUtf8(it.joinToString(" ", postfix = "\n")) } } }
        good.associateTo(LinkedHashMap()) { (name, day, numbers) -> name to "$day $numbers" }
    }.also { lines = it }
}
