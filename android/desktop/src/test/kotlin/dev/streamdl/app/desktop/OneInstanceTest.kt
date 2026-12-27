package dev.streamdl.app.desktop

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OneInstanceTest {
    private val folder = createTempDirectory().toFile()

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    // (Two locks of one Java program on the same file are refused as those of two programs are.)
    @Test
    fun a_second_start_hands_its_link_over() {
        val got = LinkedBlockingQueue<String>()
        val first = OneInstance(folder)
        assertTrue(first.claim(null) { got.put(it ?: "nothing") })
        assertFalse(OneInstance(folder).claim("stremio://a.example/manifest.json") { })
        assertEquals("stremio://a.example/manifest.json", got.poll(5, SECONDS))
        assertFalse(OneInstance(folder).claim(null) { })
        assertEquals("nothing", got.poll(5, SECONDS))
        first.close()
    }

    @Test
    fun the_installer_asks_it_to_end() {
        val got = LinkedBlockingQueue<String>()
        val first = OneInstance(folder)
        assertTrue(first.claim(null) { got.put(it ?: "nothing") })
        thread(isDaemon = true) { OneInstance(folder).endOther() }
        assertEquals(OneInstance.QUIT, got.poll(5, SECONDS))
        first.close()
    }

    @Test
    fun what_an_app_that_crashed_left_behind_is_no_obstacle() {
        folder.resolve("running.lock").writeText("")
        folder.resolve("running").writeText("1 a-word 1")
        val first = OneInstance(folder)
        assertTrue(first.claim(null) { })
        first.close()
    }
}
