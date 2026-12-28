package dev.streamdl.app.desktop

import dev.streamdl.app.platform.KeyValueStore
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

/** The app's plain settings, one small file for each group. */
internal class FileSettings private constructor(private val file: File) : KeyValueStore {
    private val values = Properties().apply { runCatching { file.reader().use(::load) } }

    @Synchronized
    override fun getString(key: String): String? = values.getProperty(key)

    @Synchronized
    override fun putString(key: String, value: String?) {
        if (value == values.getProperty(key)) return
        if (value == null) values.remove(key) else values.setProperty(key, value)
        // Written next to it and put in its place: a crash in between never leaves half a file.
        runCatching {
            file.parentFile.mkdirs()
            val new = File(file.path + ".new")
            new.writer().use { values.store(it, null) }
            replace(new, file)
        }
    }

    /** (On Windows a virus scanner can have the file open for a moment.) */
    private fun replace(new: File, old: File) {
        repeat(TRIES) {
            if (runCatching { Files.move(new.toPath(), old.toPath(), REPLACE_EXISTING) }.isSuccess) return
            Thread.sleep(20)
        }
    }

    override fun getBoolean(key: String, default: Boolean): Boolean = getString(key)?.toBooleanStrictOrNull() ?: default
    override fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())

    companion object {
        private const val TRIES = 5
        private val open = HashMap<String, FileSettings>()

        fun of(group: String): FileSettings = synchronized(open) { open.getOrPut(group) { FileSettings(Folders.data.resolve("settings/$group.properties")) } }
    }
}
