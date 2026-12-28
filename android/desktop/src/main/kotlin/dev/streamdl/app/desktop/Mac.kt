package dev.streamdl.app.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.platform.mac.CoreFoundation.CFStringRef
import com.sun.jna.platform.mac.SystemB
import com.sun.jna.platform.unix.LibCAPI.size_t
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.desktop.AppReopenedListener
import java.io.File

/** What is asked of macOS itself. Only called there. */
internal object Mac {
    @Suppress("FunctionName")
    internal interface PowerManagement : Library {
        fun IOPMAssertionCreateWithName(type: CFStringRef, level: Int, name: CFStringRef, id: IntByReference): Int
        fun IOPMAssertionRelease(id: Int): Int
    }

    /** The computer's memory, in bytes. */
    fun memory(): Long = LongByReference().also { SystemB.INSTANCE.sysctlbyname("hw.memsize", it.pointer, size_t.ByReference(size_t(8)), null, size_t(0)) }.value

    private val power by lazy { Native.load("IOKit", PowerManagement::class.java) }
    private const val ON = 255

    /** Keeps the Mac from sleeping ([screen]: its screen, too) until [release] gets what this returns. Null: not possible. */
    fun stayAwake(screen: Boolean): Int? {
        val type = CFStringRef.createCFString(if (screen) "PreventUserIdleDisplaySleep" else "PreventUserIdleSystemSleep")
        val name = CFStringRef.createCFString(if (screen) "StreamDL plays a video" else "StreamDL is downloading")
        try {
            val id = IntByReference()
            return if (power.IOPMAssertionCreateWithName(type, ON, name, id) == 0) id.value else null
        } finally {
            type.release()
            name.release()
        }
    }

    fun release(id: Int) {
        power.IOPMAssertionRelease(id)
    }

    /** A link of the app was opened ([onLink]); the app was opened once more, or its icon in the Dock was clicked ([onShow]). */
    fun listen(onLink: (String) -> Unit, onShow: () -> Unit) {
        val desktop = Desktop.getDesktop()
        if (desktop.isSupported(Desktop.Action.APP_OPEN_URI)) {
            desktop.setOpenURIHandler { event ->
                onLink(event.uri.toString())
                onShow()
            }
        }
        if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) desktop.addAppEventListener(AppReopenedListener { onShow() })
    }

    /** Opens the folder of [file] in the Finder, with the file marked. */
    fun showInFolder(file: File) {
        ProcessBuilder("/usr/bin/open", "-R", file.path).start()
    }

    /** The system's dialog for choosing a folder. Null: nothing was chosen. On the UI thread. */
    fun pickFolder(owner: Frame?, start: File?): File? {
        val key = "apple.awt.fileDialogForDirectories"
        System.setProperty(key, "true")
        try {
            val dialog = FileDialog(owner, "", FileDialog.LOAD)
            start?.let { dialog.directory = it.path }
            dialog.isVisible = true
            return dialog.file?.let { File(dialog.directory, it) }
        } finally {
            System.clearProperty(key)
        }
    }
}
