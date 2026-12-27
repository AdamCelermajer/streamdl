package dev.streamdl.app.desktop

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmallThingsTest {
    @Test
    fun an_error_is_written_down_without_what_it_says() {
        val error = IllegalStateException("https://a.example/key123/x.mkv failed", IOException("key123"))
        val text = CrashLog.describe("window", error)
        assertFalse("key123" in text || "example" in text, text)
        assertTrue("java.lang.IllegalStateException" in text && "because of java.io.IOException" in text && "SmallThingsTest" in text, text)
    }

    @Test
    fun a_library_that_did_not_come_with_the_app_is_not_looked_for_elsewhere() {
        val folder = createTempDirectory().toFile()
        val file = folder.resolve(System.mapLibraryName("b"))
        assertEquals(folder.resolve(System.mapLibraryName("a")).path, Folders.library(folder, isWhole = true, "a", "b"))
        assertEquals("a", Folders.library(folder, isWhole = false, "a", "b"))
        file.writeText("")
        for (whole in listOf(true, false)) assertEquals(file.path, Folders.library(folder, whole, "a", "b"))
        folder.deleteRecursively()
    }

    @Test
    fun only_links_of_the_app_are_taken() {
        assertTrue(isAppLink("stremio://a.example/manifest.json") && isAppLink("STREMIO:///detail/movie/tt1"))
        for (other in listOf("https://a.example/", "magnet:?xt=urn:btih:1", "C:\\a.torrent", "home", "")) assertFalse(isAppLink(other), other)
    }

    @Test
    fun a_picture_never_comes_from_another_computer_in_the_network() {
        assertTrue(OnlyPictures.allowed("https://a.example/a.jpg") && OnlyPictures.allowed(File("/home/me/Downloads/poster.jpg")))
        for (bad in listOf("\\\\server\\share\\a.jpg", "//server/share/a.jpg", "file://server/share/a.jpg", "file:///etc/passwd")) assertFalse(OnlyPictures.allowed(bad), bad)
        assertFalse(OnlyPictures.allowed(File("\\\\server\\share\\a.jpg")))
    }
}
