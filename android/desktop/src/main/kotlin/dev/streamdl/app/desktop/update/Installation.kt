package dev.streamdl.app.desktop.update

import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Os
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** How this copy of the app is replaced by a new one. */
internal interface Installation {
    /** All that can be done while the app still runs. [folder]: a place for it. */
    fun prepare(file: File, folder: File) = Unit

    /**
     * Starts what waits for the end of the app, puts the new version in its place and opens it, or opens the old one again when
     * that fails. [note]: is there until the new version has shown itself.
     */
    fun start(file: File, folder: File, note: File)

    /** Nothing of an update stays beside the app. */
    fun cleanUp() = Unit

    companion object {
        /** Null: this copy cannot be replaced (from the zip or the disk image, in a folder of somebody else, or not started as its package does). */
        fun of(program: File?): Installation? = when {
            program == null -> null
            Os.current == Os.WINDOWS -> WindowsInstallation.of(program)
            Os.current == Os.MAC -> MacInstallation.of(program)
            else -> LinuxInstallation.of(program)
        }
    }
}

/** The installer does it (packaging/StreamDL.iss). */
internal class WindowsInstallation private constructor(private val program: File) : Installation {
    override fun start(file: File, folder: File, note: File) {
        ProcessBuilder(command(file, folder)).directory(folder).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    }

    fun command(file: File, folder: File) =
        listOf(file.path, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/LOG=${folder.resolve("setup.log")}", "/reopen=${program.path}")

    companion object {
        fun of(program: File): WindowsInstallation? {
            val folder = program.absoluteFile.parentFile
            val installed = folder.resolve("unins000.exe").isFile && folder.resolve("app/files.txt").isFile
            // (Tried: Windows' own answer to this question depends on more than the folder.)
            fun mayWrite() = runCatching { File.createTempFile("StreamDL", null, folder).delete() }.getOrDefault(false)
            return if (installed && mayWrite()) WindowsInstallation(program.absoluteFile) else null
        }
    }
}

/** The new app is put beside the old one while that still runs; a script changes them afterwards ([SCRIPT]). [tools]: where the system's are. */
internal class MacInstallation(private val app: File, private val tools: String = "/usr/bin/") : Installation {
    private val new = app.resolveSibling(".StreamDL-new.app")
    private val old = app.resolveSibling(".StreamDL-old.app")

    override fun prepare(file: File, folder: File) {
        val disk = folder.resolve("disk")
        run("hdiutil", "detach", "-force", disk.path, mayFail = true)
        disk.mkdirs()
        new.deleteAll()
        run("hdiutil", "attach", "-nobrowse", "-readonly", "-noautoopen", "-mountpoint", disk.path, file.path)
        try {
            run("ditto", disk.resolve("StreamDL.app").path, new.path)
        } finally {
            run("hdiutil", "detach", "-force", disk.path, mayFail = true)
        }
        run("codesign", "--verify", "--deep", "--strict", new.path)
    }

    override fun start(file: File, folder: File, note: File) {
        start(folder, note, ProcessHandle.current().pid())
    }

    /** [process]: the one whose end is waited for. */
    fun start(folder: File, note: File, process: Long): Process {
        val script = folder.resolve("update.sh")
        script.writeText(SCRIPT)
        return ProcessBuilder("/bin/sh", script.path, process.toString(), app.path, new.path, old.path, note.path, tools)
            .directory(folder).redirectErrorStream(true).redirectOutput(folder.resolve("update.log")).start()
    }

    override fun cleanUp() {
        new.deleteAll()
        old.deleteAll()
    }

    private fun run(tool: String, vararg options: String, mayFail: Boolean = false) {
        val process = ProcessBuilder(tools + tool, *options).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        process.outputStream.close()
        if (!process.waitFor(5, TimeUnit.MINUTES)) process.destroyForcibly()
        else if (process.exitValue() == 0) return
        if (!mayFail) throw IOException("$tool did not work")
    }

    companion object {
        fun of(program: File): MacInstallation? {
            val app = program.absoluteFile.parentFile?.parentFile?.parentFile ?: return null
            // (macOS runs an app that was not put somewhere by hand from a hidden place that is gone afterwards.)
            val stays = app.name.endsWith(".app") && "/AppTranslocation/" !in app.path
            return if (stays && app.parentFile.canWriteInto() && app.canWriteInto()) MacInstallation(app) else null
        }

        /** The process to wait for, the app, the new one, where the old one waits, the note of the new version, the tools. */
        private val SCRIPT = """
            #!/bin/sh
            id=${'$'}1 app=${'$'}2 new=${'$'}3 old=${'$'}4 note=${'$'}5 tools=${'$'}6
            n=0
            while kill -0 "${'$'}id" 2>/dev/null; do
                n=${'$'}((n + 1))
                # It does not end: nothing is changed.
                [ ${'$'}n -lt 60 ] || exit 1
                sleep 1
            done
            back() {
                [ ! -e "${'$'}old" ] || { rm -rf "${'$'}app"; mv "${'$'}old" "${'$'}app"; }
                rm -rf "${'$'}new"
                "${'$'}{tools}open" "${'$'}app"
                exit 1
            }
            [ -d "${'$'}new" ] || back
            rm -rf "${'$'}old"
            mv "${'$'}app" "${'$'}old" || back
            mv "${'$'}new" "${'$'}app" || back
            "${'$'}{tools}open" "${'$'}app" || back
            # The new version takes the note away when its window is there.
            n=0
            while [ -e "${'$'}note" ]; do
                n=${'$'}((n + 1))
                if [ ${'$'}n -ge 20 ] && ! "${'$'}{tools}pgrep" -f "${'$'}app/Contents/MacOS/" >/dev/null; then back; fi
                [ ${'$'}n -lt 300 ] || exit 1
                sleep 1
            done
            rm -rf "${'$'}old"
        """.trimIndent() + "\n"
    }
}

/**
 * The package belongs to the system, and to change that takes a password. So a new version goes into the user's own folder,
 * under [copies], one folder for each; the [launcher] of the package takes the highest (packaging/linux/streamdl). [running]:
 * the folder of this version.
 */
internal class LinuxInstallation(private val copies: File, private val launcher: File, private val running: File) : Installation {
    private val new = copies.resolve(".new")

    override fun prepare(file: File, folder: File) {
        new.deleteAll()
        if (!new.mkdirs()) throw IOException("no folder")
        try {
            unpack(file)
            if (!new.resolve("bin/StreamDL").canExecute()) throw IOException("no program in it")
        } catch (e: Exception) {
            new.deleteAll()
            throw e
        }
    }

    /** Of a package for Debian the files of the app. It is one `ar` file: a line of text, then each part after 60 letters about it. */
    private fun unpack(file: File) = file.inputStream().buffered().use { input ->
        if (input.readNBytes(8).decodeToString() != "!<arch>\n") throw IOException("no package")
        while (true) {
            val about = input.readNBytes(60).decodeToString()
            if (about.length < 60) throw IOException("no files in it")
            val size = about.substring(48, 58).trim().toLong()
            if (about.substring(0, 16).trim().trimEnd('/') != "data.tar.xz") {
                input.skipNBytes(size + size % 2)
                continue
            }
            val tar = ProcessBuilder("tar", "-xJf", "-", "-C", new.path, "--no-same-owner", "--strip-components=3", "./opt/StreamDL")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            tar.outputStream.use { out ->
                val buffer = ByteArray(1 shl 16)
                var left = size
                while (left > 0) {
                    val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (read < 0) throw IOException("it ends too soon")
                    out.write(buffer, 0, read)
                    left -= read
                }
            }
            if (!tar.waitFor(5, TimeUnit.MINUTES)) tar.destroyForcibly()
            else if (tar.exitValue() == 0) return@use
            throw IOException("tar did not work")
        }
    }

    override fun start(file: File, folder: File, note: File) {
        start(note, ProcessHandle.current().pid())
    }

    /** [process]: the one whose end is waited for. */
    fun start(note: File, process: Long): Process {
        val place = copies.resolve(note.readText())
        place.deleteAll()
        if (!new.renameTo(place)) throw IOException("it cannot be put in its place")
        // (It does not end: then the new one is there at the next start.)
        return ProcessBuilder("/bin/sh", "-c", """n=0; while kill -0 "${'$'}1" 2>/dev/null; do n=${'$'}((n + 1)); [ ${'$'}n -lt 300 ] || exit 1; sleep 0.2; done; exec "${'$'}2"""", "sh", process.toString(), launcher.path)
            .directory(copies).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    }

    /** This version shows its window: it is a good one, and what was before it goes, and what was tried in vain. */
    override fun cleanUp() {
        cleanUp(System.getProperty("jpackage.app-version").orEmpty())
    }

    fun cleanUp(version: String) {
        if (running.parentFile == copies) running.resolve("works").createNewFile()
        for (copy in copies.listFiles().orEmpty()) {
            val waits = Version.isHigher(copy.name, version) && !copy.resolve("tried").exists()
            if (copy != running && !waits) copy.deleteAll()
        }
    }

    companion object {
        fun of(program: File, launcher: String? = System.getenv("STREAMDL_LAUNCHER"), copies: File = Folders.data.resolve("app")): LinuxInstallation? {
            val running = program.absoluteFile.parentFile?.parentFile ?: return null
            return launcher?.let(::File)?.takeIf { it.isAbsolute && it.canExecute() }?.let { LinuxInstallation(copies, it, running) }
        }
    }
}

private fun File.canWriteInto(): Boolean = isDirectory && java.nio.file.Files.isWritable(toPath())

/** Also a folder with all that is in it; a link only itself. */
internal fun File.deleteAll() {
    if (!java.nio.file.Files.isSymbolicLink(toPath())) listFiles()?.forEach(File::deleteAll)
    delete()
}
