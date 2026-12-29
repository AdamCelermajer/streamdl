package dev.streamdl.app.desktop.mac

import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.Os
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** With real windows, so only on a Mac. */
class CocoaTest {
    private val process = NativeLibrary.getProcess()

    private fun <T> onMain(work: () -> T): T = CompletableFuture<T>().also { done ->
        Cocoa.onMain { runCatching(work).onSuccess(done::complete).onFailure(done::completeExceptionally) }
    }.get(20, TimeUnit.SECONDS)

    private fun window(kind: Pointer): Pointer {
        // (A titled one, on the screen: such a window may become the main one.)
        val made = Cocoa.pointer(Cocoa.pointer(kind, "alloc")!!, "init")!!
        Cocoa.send(made, "setReleasedWhenClosed:", 0)
        Cocoa.send(made, "setStyleMask:", 15L)
        Cocoa.send(made, "setFrame:display:", Cocoa.Rect.ByValue().apply { width = 300.0; height = 200.0 }, 1)
        Cocoa.send(made, "orderFront:", null)
        return made
    }

    /** macOS ends the program when mpv makes a window the main one that says no to it. */
    @Test
    fun onlyTheWindowThatWasToldTakesNoKeys() {
        assumeTrue(Os.current == Os.MAC)
        assumeFalse(GraphicsEnvironment.isHeadless())
        Toolkit.getDefaultToolkit()
        fun answers(window: Pointer) = listOf("canBecomeMainWindow", "canBecomeKeyWindow").map { Cocoa.flag(window, it) }
        val (before, told, later) = onMain {
            val kind = process.getFunction("objc_allocateClassPair").invokePointer(arrayOf(Cocoa.type("NSWindow"), "WindowOfThisTest", 0L))
            process.getFunction("objc_registerClassPair").invokeVoid(arrayOf(kind))
            val first = window(kind)
            val before = answers(first)
            Cocoa.neverTakesKeys(first)
            val second = window(kind)
            val all = Triple(before, answers(first), answers(second))
            for (window in listOf(first, second)) Cocoa.send(window, "close")
            all
        }
        assertEquals(listOf(true, true), before)
        assertEquals(listOf(false, false), told)
        assertEquals(listOf(true, true), later)
    }
}
