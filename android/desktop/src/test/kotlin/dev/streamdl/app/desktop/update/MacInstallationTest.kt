package dev.streamdl.app.desktop.update

import dev.streamdl.app.desktop.Os
import org.junit.Assume.assumeFalse
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** With small scripts in place of macOS's own tools. */
class MacInstallationTest {
    private val folder = Files.createTempDirectory("mac").toFile()
    private val own = folder.resolve("own").apply { mkdirs() }
    private val tools = folder.resolve("tools").apply { mkdirs() }
    private val opened = folder.resolve("opened")
    private val note = own.resolve("installing")
    private val app = app(folder.resolve("Applications/StreamDL.app"), "old")
    private val installation = MacInstallation(app, "${tools.path}/")

    @BeforeTest
    fun setUp() {
        assumeFalse(Os.current == Os.WINDOWS)
        app(folder.resolve("disk/StreamDL.app"), "new")
        tool("hdiutil", """[ "$1" = detach ] || cp -R "${folder.path}/disk/." "$6"""")
        tool("ditto", """cp -R "$1" "$2"""")
        tool("codesign", """test -f "$4/Contents/MacOS/StreamDL"""")
        // The new version shows itself: it takes the note away.
        tool("open", """cat "$1/Contents/MacOS/StreamDL" >> "${opened.path}"; rm -f "${note.path}"""")
        tool("pgrep", "exit 1")
    }

    @AfterTest
    fun end() {
        folder.deleteRecursively()
    }

    private fun tool(name: String, work: String) = tools.resolve(name).run {
        writeText("#!/bin/sh\n$work\n")
        setExecutable(true)
    }

    private fun app(place: File, what: String): File {
        place.resolve("Contents/MacOS").mkdirs()
        place.resolve("Contents/MacOS/StreamDL").writeText("$what ")
        return place
    }

    private fun prepared() {
        installation.prepare(folder.resolve("StreamDL.dmg"), own)
        note.writeText("0.8.0")
        assertEquals("old ", what(app))
    }

    private fun what(app: File) = app.resolve("Contents/MacOS/StreamDL").readText()

    /** Runs the script as [MacInstallation.start] does, for a program that ends: `sleep`. */
    private fun change() {
        val waiting = ProcessBuilder("sleep", "1").start()
        installation.start(own, note, waiting.pid())
        assertTrue(waiting.waitFor(5, TimeUnit.SECONDS))
        val until = System.nanoTime() + 40_000_000_000
        while (System.nanoTime() < until && !(opened.isFile && app.isDirectory && app.parentFile.list()!!.size == 1)) Thread.sleep(50)
        assertEquals(listOf("StreamDL.app"), app.parentFile.list()!!.toList())
    }

    @Test
    fun `the new app takes the place of the old one and is opened`() {
        prepared()
        change()
        assertEquals("new ", what(app))
        assertEquals("new ", opened.readText())
    }

    @Test
    fun `a new app that does not start gives way to the old one`() {
        tool("open", """cat "$1/Contents/MacOS/StreamDL" >> "${opened.path}"""")
        prepared()
        change()
        assertEquals("old ", what(app))
        assertEquals("new old ", opened.readText())
        // The old one says so.
        assertTrue(note.isFile)
    }

    @Test
    fun `without the new app the old one is opened again`() {
        prepared()
        app.resolveSibling(".StreamDL-new.app").deleteRecursively()
        change()
        assertEquals("old ", what(app))
        assertEquals("old ", opened.readText())
    }

    @Test
    fun `an image that cannot be read or an app that is broken changes nothing`() {
        tool("codesign", "exit 1")
        assertFailsWith<IOException> { prepared() }
        tool("hdiutil", "exit 1")
        assertFailsWith<IOException> { prepared() }
        installation.cleanUp()
        assertEquals("old ", what(app))
        assertEquals(listOf("StreamDL.app"), app.parentFile.list()!!.toList())
    }

    @Test
    fun `an app that was not put somewhere is not replaced`() {
        assertNotNull(MacInstallation.of(app.resolve("Contents/MacOS/StreamDL")))
        val hidden = app(folder.resolve("AppTranslocation/1/d/StreamDL.app"), "old")
        assertNull(MacInstallation.of(hidden.resolve("Contents/MacOS/StreamDL")))
        assertNull(MacInstallation.of(folder.resolve("build/bin/StreamDL")))
        app.parentFile.setWritable(false)
        try {
            if (!Files.isWritable(app.parentFile.toPath())) assertNull(MacInstallation.of(app.resolve("Contents/MacOS/StreamDL")))
        } finally {
            app.parentFile.setWritable(true)
        }
        assertFalse(app.resolveSibling(".StreamDL-new.app").exists())
    }
}
