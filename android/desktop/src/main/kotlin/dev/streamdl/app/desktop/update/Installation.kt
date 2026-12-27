package dev.streamdl.app.desktop.update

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
        /** Null: this copy cannot be replaced (from the zip or the disk image, or in a folder of somebody else). */
        fun of(program: File?): Installation? = when {
            program == null -> null
            Os.current == Os.WINDOWS -> WindowsInstallation.of(program)
            Os.current == Os.MAC -> MacInstallation.of(program)
            else -> null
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

private fun File.canWriteInto(): Boolean = isDirectory && java.nio.file.Files.isWritable(toPath())

/** Also a folder with all that is in it; a link only itself. */
internal fun File.deleteAll() {
    if (!java.nio.file.Files.isSymbolicLink(toPath())) listFiles()?.forEach(File::deleteAll)
    delete()
}
