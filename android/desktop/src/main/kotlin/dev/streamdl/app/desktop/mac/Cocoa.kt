package dev.streamdl.app.desktop.mac

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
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
        arrayOf(target, selector(message), *args)

    private fun selector(name: String): Pointer = process.getFunction("sel_registerName").invokePointer(arrayOf(name))

    fun send(target: Pointer, message: String, vararg args: Any?) = send.invokeVoid(arguments(target, message, args))
    fun pointer(target: Pointer, message: String, vararg args: Any?): Pointer? = send.invokePointer(arguments(target, message, args))
    fun long(target: Pointer, message: String): Long = send.invokeLong(arguments(target, message, emptyArray()))
    fun double(target: Pointer, message: String): Double = send.invokeDouble(arguments(target, message, emptyArray()))

    /** An object that is used later: it stays until it is let go ([release]), whatever happens to it meanwhile. */
    fun retain(target: Pointer): Pointer = target.also { pointer(it, "retain") }
    fun release(target: Pointer) = send(target, "release")

    fun knows(target: Pointer, message: String): Boolean = send.invokeInt(arrayOf(target, selector("respondsToSelector:"), selector(message))) and 0xFF != 0

    /** (BOOL is one byte: the rest of what comes back means nothing.) */
    fun flag(target: Pointer, message: String): Boolean = send.invokeInt(arguments(target, message, emptyArray())) and 0xFF != 0

    fun rect(target: Pointer, message: String): Rect.ByValue {
        val function = if (Platform.isIntel()) process.getFunction("objc_msgSend_stret") else send
        return function.invoke(Rect.ByValue::class.java, arguments(target, message, emptyArray())) as Rect.ByValue
    }

    /**
     * It says no when macOS looks for a window to have the keys, or to be the main one. That is a rule of all windows of its
     * kind, for good, so it goes by the shadow, which this one loses here. One that mpv opens later still has its own and says
     * yes, as mpv relies on: it makes each new window the main one, and macOS ends a program that does so with one that says no.
     */
    fun neverTakesKeys(window: Pointer) {
        send(window, "setHasShadow:", 0)
        val kind = pointer(window, "class")
        val answer = process.getFunction("class_getMethodImplementation").invokePointer(arrayOf(type("NSWindow"), selector("hasShadow")))
        for (question in listOf("canBecomeKeyWindow", "canBecomeMainWindow")) process.getFunction("class_replaceMethod").invokePointer(arrayOf(kind, selector(question), answer, "c@:"))
    }

    /** For good, and all windows of its kind: one without a frame may lie where the menu bar can be. (mpv's own rule moves it down.) */
    fun staysInPlace(window: Pointer) {
        val question = "constrainFrameRect:toScreen:"
        val find = process.getFunction(if (Platform.isIntel()) "class_getMethodImplementation_stret" else "class_getMethodImplementation")
        val usual = find.invokePointer(arrayOf(type("NSWindow"), selector(question)))
        val rect = "{CGRect={CGPoint=dd}{CGSize=dd}}"
        process.getFunction("class_replaceMethod").invokePointer(arrayOf(process.getFunction("object_getClass").invokePointer(arrayOf(window)), selector(question), usual, "$rect@:$rect@"))
    }

    /** For good, and all windows of its kind: asked [question], [window] says what it says to [other]. */
    fun saysTheSame(window: Pointer, question: String, other: String) {
        if (!knows(window, question)) return
        val answer = process.getFunction("class_getMethodImplementation").invokePointer(arrayOf(type("NSWindow"), selector(other)))
        process.getFunction("class_replaceMethod").invokePointer(arrayOf(process.getFunction("object_getClass").invokePointer(arrayOf(window)), selector(question), answer, "c@:"))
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

    // ---- what happens to a window ------------------------------------------------------------

    private fun interface Notified : Callback {
        fun invoke(center: Pointer?, observer: Pointer?, name: Pointer?, of: Pointer?, info: Pointer?)
    }

    /**
     * Calls [work] at once, on the main thread, when one of [notifications] comes from the window [of] (null: from any), with
     * that window. To be made and closed on the main thread.
     */
    class Observer(of: Pointer?, vararg notifications: String, work: (Pointer) -> Unit) : AutoCloseable {
        // (Kept here: the system knows only its address.)
        private val callback = Notified { _, _, _, window, _ -> runCatching { work(window!!) } }
        private val center = process.getFunction("CFNotificationCenterGetLocalCenter").invokePointer(emptyArray())
        private val self = Memory(1)

        init {
            for (name in notifications) {
                val text = pointer(type("NSString"), "stringWithUTF8String:", name)
                process.getFunction("CFNotificationCenterAddObserver").invokeVoid(arrayOf(center, self, callback, text, of, DELIVER_IMMEDIATELY))
            }
        }

        override fun close() = process.getFunction("CFNotificationCenterRemoveEveryObserver").invokeVoid(arrayOf(center, self))
    }

    private const val DELIVER_IMMEDIATELY = 4L
}
