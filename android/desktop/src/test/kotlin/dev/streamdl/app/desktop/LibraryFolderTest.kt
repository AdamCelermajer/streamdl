package dev.streamdl.app.desktop

import dev.streamdl.app.platform.DownloadFolder.Usual
import dev.streamdl.app.platform.KeyValueStore
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryFolderTest {
    private val here = createTempDirectory().toFile()
    private val usual = File(here, "Downloads/StreamDL")
    private val own = File(here, "data/Downloads")

    /** Another drive than [here], where this system has one. */
    private val other = File("/dev/shm").takeIf { Os.current == Os.LINUX && it.canWrite() && Files.getFileStore(it.toPath()) != Files.getFileStore(here.toPath()) }?.let { createTempDirectory(it.toPath(), "streamdl").toFile() }

    @AfterTest
    fun clean() {
        here.deleteRecursively()
        other?.deleteRecursively()
    }

    private class Settings : KeyValueStore {
        val all = HashMap<String, Any?>()
        override fun getString(key: String): String? = all[key] as String?
        override fun putString(key: String, value: String?) { all[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = all[key] as Boolean? ?: default
        override fun putBoolean(key: String, value: Boolean) { all[key] = value }
    }

    private fun folder(settings: KeyValueStore) = LibraryFolder(settings, usual, own) { null }

    @Test
    fun the_usual_one() {
        val folder = folder(Settings())
        assertEquals(usual.path, folder.dir())
        assertEquals(own, folder.unfinished())
        assertEquals(listOf(usual.path, own.path), folder.roots())
        assertEquals(Usual.PUBLIC, folder.now.value.usual)
        assertEquals("Downloads${File.separator}StreamDL", folder.now.value.name)
    }

    @Test
    fun unfinished_ones_are_on_the_drive_of_the_library() {
        val drive = other ?: return
        val chosen = File(drive, "StreamDL")
        val settings = Settings().also { it.putString("folder", chosen.path) }
        // Not as long as something unfinished is in the folder of before.
        val part = File(own, ".staging/abc/film.mkv.part").also { it.parentFile.mkdirs(); it.writeText("a part") }
        assertEquals(own, folder(settings).unfinished())
        part.parentFile.deleteRecursively()
        val there = File(chosen, ".unfinished")
        assertEquals(there, folder(settings).unfinished())
        assertTrue(own.path in folder(settings).roots())
        // The drive is unplugged for one start (a file where its folder would be made).
        chosen.deleteRecursively()
        chosen.writeText("")
        assertEquals(own, folder(settings).unfinished())
        chosen.delete()
        assertEquals(there, folder(settings).unfinished())
        // Back to the usual folder.
        settings.putString("folder", null)
        assertEquals(own, folder(settings).unfinished())
    }
}
