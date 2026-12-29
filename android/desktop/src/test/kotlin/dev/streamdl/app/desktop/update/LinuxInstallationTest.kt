package dev.streamdl.app.desktop.update

import dev.streamdl.app.desktop.Os
import org.junit.Assume.assumeTrue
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

/** With the launcher of the package, and small scripts in place of the app. */
class LinuxInstallationTest {
    private val folder = Files.createTempDirectory("linux").toFile()
    private val opt = folder.resolve("opt/StreamDL")
    private val data = folder.resolve("data")
    private val copies = data.resolve("streamdl/app")
    private val opened = folder.resolve("opened")
    private val note = folder.resolve("installing")
    private val launcher = folder.resolve("streamdl")

    @BeforeTest
    fun setUp() {
        assumeTrue(Os.current == Os.LINUX)
        launcher("0.8.0")
        app(opt, "0.8.0")
    }

    @AfterTest
    fun end() {
        folder.deleteRecursively()
    }

    private fun launcher(version: String) {
        launcher.writeText(File("packaging/linux/streamdl").readText().replace("/opt/StreamDL", opt.path).replace("VERSION", version))
        launcher.setExecutable(true)
    }

    /** Says that it was there; one that [works] shows its window, as [LinuxInstallation.cleanUp] notes it. */
    private fun app(place: File, version: String, works: Boolean = true) = place.resolve("bin/StreamDL").run {
        parentFile.mkdirs()
        writeText("#!/bin/sh\necho \"$version \$*\" >> '${opened.path}'\n" + if (works) "[ ! -d '${copies.path}/$version' ] || touch '${copies.path}/$version/works'\n" else "exit 1\n")
        setExecutable(true)
    }

    private fun start(vararg arguments: String): List<String> {
        opened.delete()
        val process = ProcessBuilder(launcher.path, *arguments).apply { environment()["XDG_DATA_HOME"] = data.path }.start()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return opened.readLines().map(String::trim)
    }

    /** The app as it is started tells which video driver it was given. */
    private fun driver(vararg around: Pair<String, String>): String {
        val told = folder.resolve("told")
        opt.resolve("bin/StreamDL").writeText("#!/bin/sh\necho \"${'$'}STREAMDL_DECODER ${'$'}LIBVA_DRIVERS_PATH\" > '${told.path}'\n")
        val process = ProcessBuilder(launcher.path).apply { environment() += mapOf("XDG_DATA_HOME" to data.path, *around) }.start()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        return told.readText().trim()
    }

    @Test
    fun theVideoDriverOfTheAppIsUsedOnceItWasFoundGoodForThisVersion() {
        val part = "part $opt/lib/app/resources/video-driver"
        assertEquals("", driver())
        data.resolve("streamdl").mkdirs()
        data.resolve("streamdl/decoder").writeText("0.8.0\n")
        assertEquals(part, driver())
        // Started again by the app itself, and with a driver that the user has chosen.
        assertEquals(part, driver("STREAMDL_DECODER" to "part", "LIBVA_DRIVERS_PATH" to "/before"))
        assertEquals("/mine", driver("LIBVA_DRIVERS_PATH" to "/mine"))
        launcher("0.9.0")
        assertEquals("", driver())
        assertEquals("", driver("STREAMDL_DECODER" to "part", "LIBVA_DRIVERS_PATH" to "/before"))
    }

    private fun run(vararg command: String, at: File) = assertEquals(0, ProcessBuilder(*command).directory(at).redirectErrorStream(true).start().waitFor())

    /** A package as dpkg-deb makes it. */
    private fun deb(version: String, works: Boolean = true): File {
        val box = folder.resolve("box").apply { deleteRecursively() }
        app(box.resolve("tree/opt/StreamDL"), version, works)
        box.resolve("tree/usr/share/a").apply { parentFile.mkdirs() }.writeText("not the app's")
        box.resolve("debian-binary").writeText("2.0\n")
        run("tar", "-cJf", "control.tar.xz", "debian-binary", at = box)
        run("tar", "-C", "tree", "-cJf", "data.tar.xz", ".", at = box)
        return folder.resolve("StreamDL-$version-linux-x64.deb").apply {
            outputStream().use { out ->
                out.write("!<arch>\n".encodeToByteArray())
                for (part in listOf("debian-binary", "control.tar.xz", "data.tar.xz")) {
                    val bytes = box.resolve(part).readBytes()
                    out.write((part.padEnd(16) + "0".padEnd(12) + "0".padEnd(6) + "0".padEnd(6) + "100644".padEnd(8) + "${bytes.size}".padEnd(10) + "`\n").encodeToByteArray())
                    out.write(bytes)
                    if (bytes.size % 2 == 1) out.write('\n'.code)
                }
            }
        }
    }

    private fun update(version: String, works: Boolean = true, running: File = opt) {
        val installation = LinuxInstallation(copies, launcher, running)
        installation.prepare(deb(version, works), folder)
        note.writeText(version)
        opened.delete()
        val before = System.getenv("XDG_DATA_HOME")
        assertNull(before.takeIf { it == data.path })
        val waiting = ProcessBuilder("sleep", "0.5").start()
        val script = installation.start(note, waiting.pid())
        assertTrue(script.waitFor(20, TimeUnit.SECONDS))
        assertFalse(waiting.isAlive)
    }

    @Test
    fun `the package is started while there is nothing newer, with what it was given`() {
        assertEquals(listOf("0.8.0 stremio://a b/c"), start("stremio://a b/c"))
    }

    @Test
    fun `a new version goes into the user's folder and is started from there`() {
        update("0.10.0")
        assertEquals(listOf("0.10.0"), copies.list()!!.toList())
        assertFalse(copies.resolve("0.10.0/usr").exists())
        assertEquals(listOf("0.10.0 x"), start("x"))
        assertTrue(copies.resolve("0.10.0/works").exists())
        assertEquals(listOf("0.10.0"), start())
    }

    @Test
    fun `one that does not start gives way to the one before, at once and later`() {
        update("0.9.0")
        start()
        update("0.10.0", works = false, running = copies.resolve("0.9.0"))
        assertEquals(listOf("0.10.0 x", "0.9.0 x"), start("x"))
        assertEquals(listOf("0.9.0"), start())
        LinuxInstallation(copies, launcher, copies.resolve("0.9.0")).cleanUp("0.9.0")
        assertEquals(listOf("0.9.0"), copies.list()!!.toList())
    }

    @Test
    fun `a newer package wins over the copy, and the same version too`() {
        update("0.9.0")
        start()
        for (version in listOf("0.9.0", "0.10.0")) {
            launcher(version)
            app(opt, "package $version")
            assertEquals(listOf("package $version"), start())
        }
        LinuxInstallation(copies, launcher, opt).cleanUp("0.10.0")
        assertEquals(emptyList(), copies.list()!!.toList())
    }

    @Test
    fun `what is no version, or has no program, is not started`() {
        app(copies.resolve(".new"), "a")
        app(copies.resolve("9.9 b"), "b")
        copies.resolve("9.9.9/bin").mkdirs()
        assertEquals(listOf("0.8.0"), start())
    }

    @Test
    fun `a copy that waits for its first start stays, the others go`() {
        for (version in listOf("0.7.0", "0.9.0", "0.9.1")) app(copies.resolve(version), version)
        copies.resolve("0.9.0/tried").createNewFile()
        LinuxInstallation(copies, launcher, opt).cleanUp("0.8.0")
        assertEquals(listOf("0.9.1"), copies.list()!!.toList())
    }

    @Test
    fun `a file that is no package changes nothing`() {
        val installation = LinuxInstallation(copies, launcher, opt)
        val whole = deb("0.9.0").readBytes()
        for (bytes in listOf(ByteArray(0), "nothing".encodeToByteArray(), whole.copyOf(whole.size - 200), whole.copyOf(80))) {
            val file = folder.resolve("bad.deb").apply { writeBytes(bytes) }
            assertFailsWith<Exception> { installation.prepare(file, folder) }.also { assertTrue(it is IOException) }
            assertEquals(emptyList(), copies.list()!!.toList())
        }
    }

    @Test
    fun `only what its package has started is replaced`() {
        val program = opt.resolve("bin/StreamDL")
        assertNotNull(LinuxInstallation.of(program, launcher.path, copies))
        assertNull(LinuxInstallation.of(program, null, copies))
        assertNull(LinuxInstallation.of(program, "streamdl", copies))
        assertNull(LinuxInstallation.of(program, folder.resolve("none").path, copies))
    }
}
