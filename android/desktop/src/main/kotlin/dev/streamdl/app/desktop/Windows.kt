package dev.streamdl.app.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT.HRESULT
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.awt.Rectangle
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.concurrent.thread

/** What is asked of Windows itself. Only called there. */
internal object Windows {
    @Suppress("FunctionName")
    internal interface Kernel : StdCallLibrary {
        fun SetThreadExecutionState(flags: Int): Int
    }

    @Suppress("FunctionName")
    internal interface User : StdCallLibrary {
        fun AllowSetForegroundWindow(process: Int): Boolean
    }

    @Suppress("FunctionName")
    internal interface Dwm : StdCallLibrary {
        fun DwmSetWindowAttribute(window: WinDef.HWND, what: Int, value: IntByReference, size: Int): Int
    }

    @Suppress("FunctionName")
    internal interface Shell : StdCallLibrary {
        fun SHCreateItemFromParsingName(path: WString, context: Pointer?, wanted: GUID.ByReference, item: PointerByReference): HRESULT
        fun ILCreateFromPathW(path: WString): Pointer?
        fun ILFree(item: Pointer)
        fun SHOpenFolderAndSelectItems(folder: Pointer, count: Int, items: Pointer?, flags: Int): HRESULT
    }

    private val kernel by lazy { Native.load("kernel32", Kernel::class.java, W32APIOptions.DEFAULT_OPTIONS) }
    private val user by lazy { Native.load("user32", User::class.java, W32APIOptions.DEFAULT_OPTIONS) }
    private val dwm by lazy { Native.load("dwmapi", Dwm::class.java, W32APIOptions.DEFAULT_OPTIONS) }
    private val shell by lazy { Native.load("shell32", Shell::class.java, W32APIOptions.DEFAULT_OPTIONS) }

    /** The user's Downloads folder, which can be on another drive. Null: it cannot be told. */
    fun downloads(): File? = runCatching { Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Downloads) }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::File)

    /** The computer's memory, in bytes. */
    fun memory(): Long = WinBase.MEMORYSTATUSEX().also { Kernel32.INSTANCE.GlobalMemoryStatusEx(it) }.ullTotalPhys.toLong()

    /** The process [id] may put its window in front of the others. */
    fun letComeForward(id: Long) {
        runCatching { user.AllowSetForegroundWindow(id.toInt()) }
    }

    private fun handle(window: java.awt.Window) = WinDef.HWND(Native.getWindowPointer(window))

    /** Puts [window] in front of the other programs, after a click on what belongs to it but does not take the focus. */
    fun comeForward(window: java.awt.Window) {
        User32.INSTANCE.SetForegroundWindow(handle(window))
    }

    /** A title bar in the colours of the app. (Windows 10 only knows "dark".) */
    fun darkenTitle(window: java.awt.Window, color: java.awt.Color) {
        runCatching {
            dwm.DwmSetWindowAttribute(handle(window), DARK_MODE, IntByReference(1), 4)
            dwm.DwmSetWindowAttribute(handle(window), CAPTION_COLOR, IntByReference(color.red or (color.green shl 8) or (color.blue shl 16)), 4)
        }
    }

    private const val DARK_MODE = 20
    private const val CAPTION_COLOR = 35

    /**
     * Makes [window] cover its whole screen, without title bar and edges; returns what puts it back
     * exactly as it was, also when it was maximised. (Java's own full screen is the one of games: it
     * takes the screen for itself, minimises when something else is clicked, and comes back in a wrong size.)
     */
    fun coverScreen(window: java.awt.Window): () -> Unit = withoutFrame(window) { handle, screen -> moveTo(handle, screen) }

    /** Takes title bar and edges from [window] and leaves its place to others; returns what puts it back exactly as it was. */
    fun withoutFrame(window: java.awt.Window): () -> Unit = withoutFrame(window) { handle, _ ->
        // (Only a new size tells Java that it is no longer maximised, and else Java makes it that again with its next place.)
        val rect = WinDef.RECT()
        User32.INSTANCE.GetWindowRect(handle, rect)
        rect.bottom -= 1
        moveTo(handle, rect)
    }

    private fun withoutFrame(window: java.awt.Window, place: (WinDef.HWND, WinDef.RECT) -> Unit): () -> Unit {
        val handle = handle(window)
        val user = User32.INSTANCE
        val before = WinUser.WINDOWPLACEMENT()
        val rect = WinDef.RECT()
        val screen = WinUser.MONITORINFO()
        user.GetWindowPlacement(handle, before)
        user.GetWindowRect(handle, rect)
        user.GetMonitorInfo(user.MonitorFromWindow(handle, WinUser.MONITOR_DEFAULTTONEAREST), screen)
        val style = user.GetWindowLong(handle, WinUser.GWL_STYLE)
        // (No longer maximised either: Windows + Down would first make it small.)
        user.SetWindowLong(handle, WinUser.GWL_STYLE, style and (FRAME or WinUser.WS_MAXIMIZE).inv())
        place(handle, screen.rcMonitor)
        val screens = screens()
        return {
            if (window.isDisplayable) {
                // The screen it was on can be gone by now.
                screens().takeIf { it != screens }?.let { left -> for (at in listOf(rect, before.rcNormalPosition)) move(at, left) }
                uncoverScreen(handle, style, rect, before)
            }
        }
    }

    private fun uncoverScreen(handle: WinDef.HWND, style: Int, rect: WinDef.RECT, place: WinUser.WINDOWPLACEMENT) {
        val user = User32.INSTANCE
        val now = user.GetWindowLong(handle, WinUser.GWL_STYLE)
        val maximised = place.showCmd == WinUser.SW_SHOWMAXIMIZED
        user.SetWindowLong(handle, WinUser.GWL_STYLE, (now or (style and FRAME)) and WinUser.WS_MAXIMIZE.inv())
        when {
            now and WinUser.WS_MINIMIZE != 0 -> {
                // It stays minimised: this is for when it comes back.
                if (maximised) place.flags = RESTORE_TO_MAXIMISED
                place.showCmd = WinUser.SW_SHOWMINNOACTIVE
                newFrame(handle)
                user.SetWindowPlacement(handle, place)
            }
            maximised -> {
                newFrame(handle)
                // From the size of the screen: if it had its new size already, Windows would go on drawing the edge of a window
                // that is not maximised. Its place comes last, for when it is no longer maximised: before, the window would be small first.
                atOnce(handle) {
                    user.ShowWindow(handle, WinUser.SW_SHOWMAXIMIZED)
                    user.SetWindowPlacement(handle, place)
                }
            }
            else -> moveTo(handle, rect)
        }
    }

    /** The screens there are, in Windows' own points; the first is the one where windows open. */
    internal fun screens(): List<Rectangle> {
        val all = ArrayList<Rectangle>()
        User32.INSTANCE.EnumDisplayMonitors(null, null, { monitor, _, _, _ ->
            val info = WinUser.MONITORINFO()
            if (User32.INSTANCE.GetMonitorInfo(monitor, info).booleanValue()) {
                all.add(if (info.dwFlags and WinUser.MONITORINFOF_PRIMARY != 0) 0 else all.size, info.rcMonitor.toRectangle())
            }
            1
        }, WinDef.LPARAM(0))
        return all
    }

    internal fun move(rect: WinDef.RECT, screens: List<Rectangle>) = WindowPlace.onScreen(rect.toRectangle(), screens).let { to ->
        rect.left = to.x
        rect.top = to.y
        rect.right = to.x + to.width
        rect.bottom = to.y + to.height
    }

    /** The window has the edges of its new style. */
    private fun newFrame(handle: WinDef.HWND) {
        User32.INSTANCE.SetWindowPos(handle, null, 0, 0, 0, 0, STAY or WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE)
    }

    /** Without the movement Windows shows when a window is maximised. */
    private fun atOnce(handle: WinDef.HWND, change: () -> Unit) {
        fun still(on: Int) = runCatching { dwm.DwmSetWindowAttribute(handle, NO_MOVEMENT, IntByReference(on), 4) }
        still(1)
        change()
        still(0)
    }

    private const val NO_MOVEMENT = 3

    private fun moveTo(handle: WinDef.HWND, to: WinDef.RECT) {
        User32.INSTANCE.SetWindowPos(handle, null, to.left, to.top, to.right - to.left, to.bottom - to.top, STAY)
    }

    private const val STAY = WinUser.SWP_NOZORDER or WinUser.SWP_NOOWNERZORDER or WinUser.SWP_NOACTIVATE or WinUser.SWP_FRAMECHANGED

    /** (Not the button that minimises: without it Windows + M leaves the window where it is.) */
    private const val FRAME = WinUser.WS_CAPTION or WinUser.WS_THICKFRAME or WinUser.WS_MAXIMIZEBOX
    private const val RESTORE_TO_MAXIMISED = 2

    private const val CONTINUOUS = 0x80000000.toInt()
    private const val SYSTEM_REQUIRED = 1
    private const val DISPLAY_REQUIRED = 2

    /** Holds for the calling thread, until it asks again or ends. */
    fun stayAwake(system: Boolean, screen: Boolean) {
        kernel.SetThreadExecutionState(CONTINUOUS or (if (system || screen) SYSTEM_REQUIRED else 0) or (if (screen) DISPLAY_REQUIRED else 0))
    }

    /** Opens the folder of [file] in Explorer, with the file marked. */
    fun showInFolder(file: File): Unit = withCom {
        val item = shell.ILCreateFromPathW(WString(file.path)) ?: throw IOException("not found")
        try {
            check(shell.SHOpenFolderAndSelectItems(item, 0, null, 0))
        } finally {
            shell.ILFree(item)
        }
    }

    /** The system's dialog for choosing a folder, over the window [owner]. Null: nothing was chosen. Blocking. */
    fun pickFolder(owner: Pointer?, start: File?): File? = withCom {
        val dialog = FileDialog(create(OPEN_DIALOG, FILE_OPEN_DIALOG))
        try {
            dialog.set(PICK_FOLDERS or FORCE_FILE_SYSTEM)
            start?.takeIf { it.isDirectory }?.let { folder ->
                val at = PointerByReference()
                if (shell.SHCreateItemFromParsingName(WString(folder.path), null, GUID.ByReference(SHELL_ITEM), at).toInt() == 0) {
                    ShellItem(at.value).run {
                        dialog.startAt(this)
                        Release()
                    }
                }
            }
            dialog.show(owner)?.let(::File)
        } finally {
            dialog.Release()
        }
    }

    private val OPEN_DIALOG = GUID("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}")
    private val FILE_OPEN_DIALOG = GUID("{D57C7288-D4AD-4768-BE02-9D969532D960}")
    private val SHELL_ITEM = GUID("{43826D1E-E718-42EE-BC55-A1E261C37BFE}")
    private const val PICK_FOLDERS = 0x20
    private const val FORCE_FILE_SYSTEM = 0x40
    private const val CANCELLED = 0x800704C7.toInt()

    private fun create(what: GUID, wanted: GUID): Pointer {
        val made = PointerByReference()
        check(Ole32.INSTANCE.CoCreateInstance(what, null, WTypes.CLSCTX_INPROC_SERVER, wanted, made))
        return made.value
    }

    private fun check(result: HRESULT) {
        if (result.toInt() < 0) throw IOException("Windows says 0x${result.toInt().toUInt().toString(16)}")
    }

    /** IFileOpenDialog. The numbers: the place of a function in its table (ShObjIdl_core.h). */
    private class FileDialog(at: Pointer) : Unknown(at) {
        private fun call(function: Int, vararg args: Any?): HRESULT =
            _invokeNativeObject(function, arrayOf(pointer, *args), HRESULT::class.java) as HRESULT

        fun set(more: Int) {
            val now = IntByReference()
            check(call(10, now))
            check(call(9, now.value or more))
        }

        fun startAt(folder: ShellItem) {
            call(12, folder.pointer)
        }

        fun show(owner: Pointer?): String? {
            val result = call(3, owner)
            if (result.toInt() == CANCELLED) return null
            check(result)
            val chosen = PointerByReference()
            check(call(20, chosen))
            return ShellItem(chosen.value).run { path().also { Release() } }
        }
    }

    /** IShellItem. */
    private class ShellItem(at: Pointer) : Unknown(at) {
        fun path(): String {
            val name = PointerByReference()
            check(_invokeNativeObject(5, arrayOf(pointer, 0x80058000.toInt(), name), HRESULT::class.java) as HRESULT)
            return name.value.getWideString(0).also { Ole32.INSTANCE.CoTaskMemFree(name.value) }
        }
    }

    /** [work] on a thread that may show such dialogs, and waits for it. */
    private fun <T> withCom(work: () -> T): T {
        val result = CompletableFuture<T>()
        thread(name = "windows-shell", isDaemon = true) {
            Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED or Ole32.COINIT_DISABLE_OLE1DDE)
            try {
                result.complete(work())
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            } finally {
                Ole32.INSTANCE.CoUninitialize()
            }
        }
        return try {
            result.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
