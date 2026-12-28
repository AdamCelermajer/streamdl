package dev.streamdl.app.desktop

import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Errors nobody took care of, in a small file in the app's data folder. Only what kind of error and
 * where in the code: a message can hold an address, and an address can hold a key.
 */
internal object CrashLog {
    private const val MAX_BYTES = 64 * 1024L
    private const val FRAMES = 40
    private val file = File(Folders.data, "errors.txt")

    /** From now on, for every thread. */
    fun install() = Thread.setDefaultUncaughtExceptionHandler { thread, error -> write(thread.name, error) }

    @Synchronized
    fun write(where: String, error: Throwable) {
        val text = describe(where, error)
        System.err.print(text)
        runCatching {
            file.parentFile.mkdirs()
            if (file.length() + text.length > MAX_BYTES) file.delete()
            file.appendText(text)
        }
    }

    internal fun describe(where: String, error: Throwable): String = buildString {
        append(Instant.now().truncatedTo(ChronoUnit.SECONDS)).append(" StreamDL ").append(System.getProperty("jpackage.app-version") ?: "").append(' ').append(where).append('\n')
        var cause: Throwable? = error
        val seen = HashSet<Throwable>()
        while (cause != null && seen.add(cause)) {
            append(if (seen.size == 1) "" else "because of ").append(cause.javaClass.name).append('\n')
            cause.stackTrace.take(FRAMES).forEach { append("  ").append(it).append('\n') }
            cause = cause.cause
        }
    }
}
