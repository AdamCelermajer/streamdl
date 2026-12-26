package dev.streamdl.app.desktop.player

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Os

/**
 * The part of libmpv's C interface (client.h) that is used here. Only [mpv_wakeup] may be called
 * beside another call; all others come from the one thread of [Mpv].
 */
@Suppress("FunctionName")
internal interface LibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(mpv: Pointer): Int
    fun mpv_set_option_string(mpv: Pointer, name: String, value: String): Int
    fun mpv_command_async(mpv: Pointer, id: Long, args: Array<String?>): Int
    fun mpv_observe_property(mpv: Pointer, id: Long, name: String, format: Int): Int
    fun mpv_get_property(mpv: Pointer, name: String, format: Int, value: Pointer): Int
    fun mpv_get_property_string(mpv: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer)
    fun mpv_wait_event(mpv: Pointer, seconds: Double): Pointer
    fun mpv_wakeup(mpv: Pointer)
    fun mpv_terminate_destroy(mpv: Pointer)

    companion object {
        const val EVENT_NONE = 0
        const val EVENT_SHUTDOWN = 1
        const val EVENT_START_FILE = 6
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
        const val EVENT_VIDEO_RECONFIG = 17
        const val EVENT_PLAYBACK_RESTART = 21
        const val EVENT_PROPERTY_CHANGE = 22
        const val END_ERROR = 4
        const val FORMAT_NONE = 0
        const val FORMAT_FLAG = 3
        const val FORMAT_DOUBLE = 5

        /** Throws UnsatisfiedLinkError when it is not there. */
        val instance: LibMpv by lazy {
            // mpv does not start where numbers are written with a comma.
            if (Os.current != Os.WINDOWS) Native.load(null, Locale::class.java).setlocale(if (Os.current == Os.MAC) 4 else 1, "C")
            val name = Folders.library("libmpv-2", "mpv-2", "mpv")
            Native.load(if (Os.current == Os.LINUX && name == "libmpv-2") "libmpv.so.2" else name, LibMpv::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
        }
    }

    interface Locale : Library {
        fun setlocale(category: Int, locale: String): String?
    }
}
