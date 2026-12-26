package dev.streamdl.app.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.streamdl.app.bridge.bridgeVersion
import dev.streamdl.app.desktop.player.LibMpv
import kotlinx.coroutines.delay
import java.io.File
import kotlin.system.exitProcess

/**
 * What the build asks of the finished app. `-Dstreamdl.check=true`: loads the libraries that came with it, prints their
 * versions and ends. `-Dstreamdl.check=screens`: after that it also shows its screens one after the other (with the sample
 * data of `-Dstreamdl.fake=true`) and ends; in such a run Java learns what a start needs (packaging/pack.py).
 */
internal object Check {
    private val mode: String? = System.getProperty("streamdl.check")
    private val pages = listOf("home", "detail/movie/fake%3Amovie1", "detail/series/fake%3Ashow1", "discover", "library", "downloads", "settings", "home")

    val wanted: Boolean = mode != null

    /** The page to show now, two seconds each; null when this is no such run. */
    @Composable
    fun page(onDone: () -> Unit): String? {
        if (mode != "screens") return null
        var at by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            while (at < pages.lastIndex) {
                delay(2000)
                at++
            }
            delay(2000)
            onDone()
        }
        return pages[at]
    }

    /** Throws when one of them is missing or does not fit. Ends the program when nothing else is to be checked. */
    fun libraries() {
        for (name in listOf(Folders.library("stremio_bridge"), Folders.library("libmpv-2", "mpv"))) {
            check(File(name).isAbsolute) { "$name did not come with the app (${Folders.natives})" }
        }
        // The first call also compares the checksums of all functions with the library's.
        System.setProperty("uniffi.component.stremio_bridge.libraryOverride", Folders.library("stremio_bridge"))
        println("CHECK bridge ${bridgeVersion()}")
        val lib = LibMpv.instance
        val mpv = checkNotNull(lib.mpv_create()) { "mpv cannot start" }
        for ((name, value) in listOf("config" to "no", "vo" to "null", "ao" to "null", "terminal" to "no")) lib.mpv_set_option_string(mpv, name, value)
        check(lib.mpv_initialize(mpv) >= 0) { "mpv cannot start" }
        for (name in listOf("mpv-version", "ffmpeg-version")) println("CHECK $name ${lib.mpv_get_property_string(mpv, name)?.getString(0)}")
        lib.mpv_terminate_destroy(mpv)
        println("CHECK java ${System.getProperty("java.version")}, ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
        if (mode != "screens") exitProcess(0)
    }
}
