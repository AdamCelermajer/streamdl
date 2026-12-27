package dev.streamdl.app.desktop

import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.DownloadFolder.Now
import dev.streamdl.app.platform.DownloadFolder.Usual
import dev.streamdl.app.platform.KeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * The folder finished downloads go to: Downloads/StreamDL, or one the user chose. Unfinished ones are
 * in a folder of the app's own ([unfinished]), out of sight.
 */
internal class LibraryFolder(
    private val settings: KeyValueStore,
    private val usual: File,
    private val ownDir: File,
    private val choose: suspend (File?) -> File?,
) : DownloadFolder {
    /** Null: the usual one. */
    private var chosen: String?
        get() = settings.getString(KEY_CHOSEN)
        set(value) = settings.putString(KEY_CHOSEN, value)

    /** Folders that are not used any more, and can still hold downloads. */
    private var before: List<String>
        get() = settings.getString(KEY_BEFORE)?.split('\n').orEmpty().filter { it.isNotEmpty() }
        set(value) = settings.putString(KEY_BEFORE, value.distinct().joinToString("\n"))

    private val dir: File get() = chosen?.let(::File) ?: usual

    private val _now = MutableStateFlow(look())
    override val now: StateFlow<Now> get() = _now

    private fun look() = Now(chosen ?: nameOf(Usual.PUBLIC), if (chosen == null) Usual.PUBLIC else null, canOpen = true)

    override val usuals: List<Usual> = listOf(Usual.PUBLIC)
    override fun nameOf(usual: Usual): String = "Downloads${File.separator}${this.usual.name}"

    /** For `BridgeConfig.libraryDir`. (One that is not there now, on a drive that is unplugged, stays the chosen one.) */
    fun dir(): String = dir.path

    /** For `BridgeConfig.libraryRoots`. (With the folder of unfinished ones also while its drive is unplugged: what was begun there waits for it.) */
    fun roots(): List<String> = (before + usual.path + ownDir.path + listOfNotNull(settings.getString(KEY_UNFINISHED))).distinct()

    /**
     * For `BridgeConfig.downloadsDir`, at the start: on the drive of the library, so that a finished
     * video is only renamed, and a small system drive is not filled. Not on one that keeps no holes in
     * files: a film's end arrives before its middle, and the system would first write 60 GB of zeros.
     * Another installation can have its library there too: each has a folder of its own.
     * It changes only when nothing unfinished is in the one of before.
     */
    fun unfinished(): File {
        val saved = settings.getString(KEY_UNFINISHED)?.let(::File) ?: ownDir
        // (An older version had one for all installations. The core takes what is this one's from there.)
        val used = if (saved.name == UNFINISHED) File(saved, id) else saved
        // The drive is unplugged: only for this time.
        if (used != ownDir && used.startsWith(dir) && !usable(used)) return ownDir.also { it.mkdirs() }
        val wanted = if (sameDrive(dir, ownDir) || !keepsHoles(dir)) ownDir else File(dir, UNFINISHED).resolve(id)
        val now = if (used == wanted || listOf(used, saved).any { hasSomething(File(it, STAGING)) }) used else wanted
        if (!usable(now)) return ownDir.also { it.mkdirs() }
        if (now != saved) {
            // (What was only watched is not kept.)
            if (now != used) File(used, TORRENTS).deleteRecursively()
            before = before + saved.path
            settings.putString(KEY_UNFINISHED, now.path)
        }
        if (now != ownDir && Os.current == Os.WINDOWS) runCatching { Files.setAttribute(now.parentFile.toPath(), "dos:hidden", true) }
        return now
    }

    /** The name of this installation's folder among those of others. */
    private val id: String
        get() = settings.getString(KEY_ID) ?: UUID.randomUUID().toString().take(8).also { settings.putString(KEY_ID, it) }

    /** Also true when it cannot be read. */
    private fun hasSomething(folder: File): Boolean = folder.list()?.isNotEmpty() ?: folder.exists()

    private fun sameDrive(a: File, b: File): Boolean = runCatching { Files.getFileStore(there(a)) == Files.getFileStore(there(b)) }.getOrDefault(true)

    private fun keepsHoles(folder: File): Boolean = runCatching { Files.getFileStore(there(folder)).type().lowercase() in WITH_HOLES }.getOrDefault(false)

    /** [folder], or the one above it that is there already. */
    private fun there(folder: File): Path = generateSequence(folder.absoluteFile) { it.parentFile }.first { it.exists() }.toPath()

    override suspend fun use(usual: Usual): String? = apply(null)

    override suspend fun pick(older: Boolean): String? {
        val picked = try {
            choose(runCatching { there(dir).toFile() }.getOrNull()) ?: return null
        } catch (e: IOException) {
            return "The folder dialog could not be opened"
        }
        return withContext(Dispatchers.IO) {
            val root = rootIn(picked)
            if (!usable(root)) return@withContext "This folder cannot be written to"
            // As the disk writes it: the same folder has the same name each time.
            val name = runCatching { root.toPath().toRealPath().toString() }.getOrDefault(root.absolutePath)
            apply(name.takeIf { File(it) != runCatching { usual.toPath().toRealPath().toFile() }.getOrDefault(usual) })
        }
    }

    /** The folder itself when it is the app's (by its name, or by what is in it), else one of its own in there. */
    private fun rootIn(picked: File): File = if (picked.name.equals(NAME, ignoreCase = true) || isOurs(picked)) picked else File(picked, NAME)

    private fun isOurs(folder: File): Boolean = listOf("Movies", "Shows").any { top ->
        File(folder, top).listFiles(File::isDirectory).orEmpty().take(50).any { title -> title.list().orEmpty().any { it.startsWith(".streamdl") } }
    }

    private fun usable(folder: File): Boolean = runCatching {
        Files.createDirectories(folder.toPath())
        Files.delete(Files.createTempFile(folder.toPath(), ".streamdl", ".tmp"))
    }.isSuccess

    private suspend fun apply(choice: String?): String? {
        if (choice == chosen) return null
        before = before + dir.path
        chosen = choice
        withContext(Dispatchers.IO) { CoreProvider.await().setLibraryDir(dir()) }
        _now.value = look()
        return null
    }

    override fun open(): String? = try {
        dir.mkdirs()
        Desktop.getDesktop().open(dir)
        null
    } catch (e: Exception) {
        "The folder cannot be opened: ${dir.path}"
    }

    companion object {
        const val NAME = "StreamDL"
        private const val UNFINISHED = ".unfinished"
        private const val STAGING = ".staging"
        private const val TORRENTS = ".torrents"
        private val WITH_HOLES = setOf("ntfs", "refs", "apfs", "ext4", "ext2/ext3", "btrfs", "xfs", "f2fs", "zfs", "tmpfs")
        private const val KEY_CHOSEN = "folder"
        private const val KEY_BEFORE = "before"
        private const val KEY_UNFINISHED = "unfinished"
        private const val KEY_ID = "id"

        /** Marks [file] in the system's file manager. Returns what went wrong, in words, or null. */
        fun show(file: File): String? {
            if (!file.isFile) return "This file is no longer there"
            return try {
                when (Os.current) {
                    Os.WINDOWS -> Windows.showInFolder(file)
                    Os.MAC -> Mac.showInFolder(file)
                    Os.LINUX -> Desktop.getDesktop().open(file.parentFile)
                }
                null
            } catch (e: Exception) {
                "The folder cannot be opened: ${file.parent}"
            }
        }
    }
}
