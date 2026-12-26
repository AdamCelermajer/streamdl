package dev.streamdl.app.desktop.mac

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.util.concurrent.ConcurrentLinkedQueue

/** Messages to macOS's own objects, and its main thread: windows may be touched only there. */
internal object Cocoa {
    // (Java's windows have loaded all of it.)
    private val process: NativeLibrary = NativeLibrary.getProcess()
    private val send: Function = process.getFunction("objc_msgSend")

    @Structure.FieldOrder("x", "y", "width", "height")
    open class Rect : Structure() {
        @JvmField var x = 0.0
        @JvmField var y = 0.0
        @JvmField var width = 0.0
        @JvmField var height = 0.0

        class ByValue : Rect(), Structure.ByValue
    }

    private fun arguments(target: Pointer, message: String, args: Array<out Any?>): Array<Any?> =
        arrayOf(target, process.getFunction("sel_registerName").invokePointer(arrayOf(message)), *args)

    fun send(target: Pointer, message: String, vararg args: Any?) = send.invokeVoid(arguments(target, message, args))
    fun pointer(target: Pointer, message: String, vararg args: Any?): Pointer? = send.invokePointer(arguments(target, message, args))
    fun long(target: Pointer, message: String): Long = send.invokeLong(arguments(target, message, emptyArray()))

    /** (BOOL is one byte: the rest of what comes back means nothing.) */
    fun flag(target: Pointer, message: String): Boolean = send.invokeInt(arguments(target, message, emptyArray())) and 0xFF != 0

    fun rect(target: Pointer, message: String): Rect.ByValue {
        val function = if (Platform.isIntel()) process.getFunction("objc_msgSend_stret") else send
        return function.invoke(Rect.ByValue::class.java, arguments(target, message, emptyArray())) as Rect.ByValue
    }

    fun type(name: String): Pointer = process.getFunction("objc_getClass").invokePointer(arrayOf(name))

    // ---- the main thread ---------------------------------------------------------------------

    private fun interface Work : Callback {
        fun invoke(nothing: Pointer?)
    }

    private val waiting = ConcurrentLinkedQueue<() -> Unit>()
    private val next = Work { waiting.poll()?.let { runCatching(it) } }

    /** [work] runs there soon, one after the other. Nobody waits for it: the main thread can be waiting for Java. */
    fun onMain(work: () -> Unit) {
        waiting += work
        process.getFunction("dispatch_async_f").invokeVoid(arrayOf(process.getGlobalVariableAddress("_dispatch_main_q"), null, next))
    }
}
