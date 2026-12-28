package dev.streamdl.app.desktop

import dev.streamdl.app.platform.DownloadFolder.Usual
import dev.streamdl.app.platform.KeyValueStore
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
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
        val there = folder(settings).unfinished()
        assertEquals(File(chosen, ".unfinished"), there.parentFile)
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

    @Test
    fun the_folder_of_unfinished_ones_is_known_while_its_drive_is_unplugged() {
        val drive = other ?: return
        val chosen = File(drive, "StreamDL")
        val settings = Settings().also { it.putString("folder", chosen.path) }
        val there = folder(settings).unfinished()
        assertTrue(there.path in folder(settings).roots())
        val part = File(there, ".staging/abc/film.mkv.part").also { it.parentFile.mkdirs(); it.writeText("a part") }
        // Unplugged (a file where its folder would be made), and back under another name.
        val renamed = File(drive, "F/StreamDL").also { it.parentFile.mkdirs() }
        assertTrue(chosen.renameTo(renamed))
        chosen.writeText("")
        folder(settings).let {
            assertEquals(own, it.unfinished())
            assertTrue(there.path in it.roots())
        }
        settings.putString("folder", renamed.path)
        folder(settings).let {
            val now = it.unfinished()
            assertTrue(File(now, part.relativeTo(there).path).isFile, now.path)
            assertTrue(there.path in it.roots() && now.path in it.roots())
        }
    }

    @Test
    fun two_installations_with_one_library_leave_each_others_unfinished_ones() {
        val drive = other ?: return
        val chosen = File(drive, "StreamDL")
        val (one, two) = List(2) { Settings().also { it.putString("folder", chosen.path) } }
        val a = folder(one).unfinished()
        val b = folder(two).unfinished()
        assertNotEquals(a, b)
        val watched = File(a, ".torrents/abc/0").also { it.parentFile.mkdirs(); it.writeText("a part") }
        two.putString("folder", null)
        folder(two).unfinished()
        assertTrue(watched.exists())
    }

    @Test
    fun the_folder_an_older_version_had_for_all_installations_stays() {
        val drive = other ?: return
        val shared = File(drive, "StreamDL/.unfinished")
        val part = File(shared, ".staging/abc/film.mkv.part").also { it.parentFile.mkdirs(); it.writeText("a part") }
        val torrent = File(shared, ".torrents/abc/0").also { it.parentFile.mkdirs(); it.writeText("a part") }
        val settings = Settings().also { it.putString("folder", shared.parent); it.putString("unfinished", shared.path) }
        val now = folder(settings).unfinished()
        assertEquals(shared, now.parentFile)
        assertTrue(shared.path in folder(settings).roots())
        // Another folder is chosen, before what is this installation's was taken from there.
        settings.putString("unfinished", shared.path)
        settings.putString("folder", null)
        assertEquals(now, folder(settings).unfinished())
        assertEquals(own, folder(settings).unfinished())
        assertTrue(part.exists() && torrent.exists())
    }
}
