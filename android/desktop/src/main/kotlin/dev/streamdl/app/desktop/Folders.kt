package dev.streamdl.app.desktop

import java.io.File

internal enum class Os {
    WINDOWS, MAC, LINUX;

    companion object {
        val current: Os = System.getProperty("os.name").lowercase().let {
            when {
                it.startsWith("windows") -> WINDOWS
                it.startsWith("mac") -> MAC
                else -> LINUX
            }
        }
    }
}

/** The app's folders, where each system expects them. `-Dstreamdl.home=<folder>` puts all of them in one place (tests). */
internal object Folders {
    private val home = File(System.getProperty("user.home"))
    /** All of them in one place (tests). */
    val all: File? = System.getProperty("streamdl.home")?.let(::File)

    private fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }?.let(::File)

    val data: File = all?.resolve("data") ?: when (Os.current) {
        Os.WINDOWS -> (env("LOCALAPPDATA") ?: home.resolve("AppData/Local")).resolve("StreamDL/data")
        Os.MAC -> home.resolve("Library/Application Support/StreamDL")
        Os.LINUX -> (env("XDG_DATA_HOME") ?: home.resolve(".local/share")).resolve("streamdl")
    }

    val cache: File = all?.resolve("cache") ?: when (Os.current) {
        Os.WINDOWS -> (env("LOCALAPPDATA") ?: home.resolve("AppData/Local")).resolve("StreamDL/cache")
        Os.MAC -> home.resolve("Library/Caches/StreamDL")
        Os.LINUX -> (env("XDG_CACHE_HOME") ?: home.resolve(".cache")).resolve("streamdl")
    }

    /** Finished downloads, unless the user chose another folder ([LibraryFolder]). */
    val downloads: File = (all?.resolve("Downloads") ?: (if (Os.current == Os.WINDOWS) Windows.downloads() else null) ?: home.resolve("Downloads")).resolve(LibraryFolder.NAME)

    /** Unfinished ones, out of the user's sight. */
    val unfinished: File = data.resolve("Downloads")

    /** Where the Rust bridge and libmpv are. */
    val natives: File? = (System.getProperty("compose.application.resources.dir") ?: System.getProperty("streamdl.natives"))?.let(::File)

    /**
     * The path of a library that came with the app. Without one, where the app was built from its source or on Linux, its plain
     * name: then the system looks for it. (What people get never takes one from elsewhere.)
     */
    fun library(vararg names: String): String = library(natives, isWhole = Os.current != Os.LINUX && System.getProperty("jpackage.app-version") != null, *names)

    internal fun library(folder: File?, isWhole: Boolean, vararg names: String): String {
        val files = names.mapNotNull { folder?.resolve(System.mapLibraryName(it)) }
        return (files.firstOrNull { it.isFile } ?: files.firstOrNull()?.takeIf { isWhole })?.absolutePath ?: names.first()
    }
}
