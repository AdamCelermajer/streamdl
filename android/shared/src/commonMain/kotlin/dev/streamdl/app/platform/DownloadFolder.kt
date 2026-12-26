package dev.streamdl.app.platform

import kotlinx.coroutines.flow.StateFlow

/** Where finished downloads go, on a platform where the user can choose (Android). */
interface DownloadFolder {
    /** A folder that can be chosen without looking for it. */
    enum class Usual { PUBLIC, APP_ONLY }

    data class Now(
        /** "Download/StreamDL", "SD card/Films". */
        val name: String,
        /** Null: one the user picked. */
        val usual: Usual?,
        /** A file manager can show it. */
        val canOpen: Boolean,
        /** The app was here before and may not read what it left: only the user can give it back. */
        val hasOlder: Boolean = false,
    )

    val now: StateFlow<Now>

    fun nameOf(usual: Usual): String

    /** Finished downloads go there from now on. Returns what went wrong, in words, or null. */
    suspend fun use(usual: Usual): String?

    /**
     * The system's folder picker. Returns what went wrong, in words, or null (also when nothing was
     * picked). [older]: it opens at the folder of [Now.hasOlder].
     */
    suspend fun pick(older: Boolean = false): String?

    /** Shows the folder in a file manager. */
    fun open(): String?
}

/** A downloaded video: a plain path (on Windows "C:\\..." or "\\\\server\\..."), or an address in a folder the user picked. */
fun isDownloadedFile(url: String): Boolean =
    url.startsWith("/") || url.startsWith("content://") || url.startsWith("\\\\") || WINDOWS_PATH.containsMatchIn(url)

private val WINDOWS_PATH = Regex("^[A-Za-z]:[\\\\/]")
