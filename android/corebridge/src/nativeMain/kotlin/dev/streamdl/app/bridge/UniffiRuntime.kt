@file:OptIn(ExperimentalForeignApi::class)

package dev.streamdl.app.bridge

import dev.streamdl.corebridge.ffi.ForeignBytes
import dev.streamdl.corebridge.ffi.RustBuffer
import dev.streamdl.corebridge.ffi.RustCallStatus
import dev.streamdl.corebridge.ffi.UniffiRustFutureContinuationCallback
import dev.streamdl.corebridge.ffi.streamdl_register_event_listener
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// The Kotlin/Native runtime of the generated bindings (stremio_bridge_native.kt): what UniFFI's
// JVM file implements with JNA, written for cinterop on UniFFI's C header. The names and the
// rules are the JVM file's (UniFFI 0.33, contract version 33), so the generated FfiConverters
// and the Bridge class compile here unchanged. docs/IOS_DESIGN.md 2.2.

/** A RustBuffer passed by value (JVM: `RustBuffer.ByValue`). */
public typealias RustBufferByValue = CValue<RustBuffer>

/** The out-parameter of every call (JVM: a JNA `Pointer` to `UniffiRustCallStatus`). */
public typealias UniffiStatus = CPointer<RustCallStatus>

public class InternalException(message: String) : kotlin.Exception(message)

// ---- Bytes -------------------------------------------------------------------------------------

/**
 * The part of `java.nio.ByteBuffer` the generated converters use: big-endian reads and writes
 * over a byte array.
 */
public class ByteBuffer(private val bytes: ByteArray) {
    private var pos = 0

    public fun position(): Int = pos
    public fun hasRemaining(): Boolean = pos < bytes.size

    private fun need(n: Int) {
        if (pos + n > bytes.size) throw IndexOutOfBoundsException("buffer: need $n bytes at $pos of ${bytes.size}")
    }

    public fun get(): Byte {
        need(1)
        return bytes[pos++]
    }

    public fun get(dst: ByteArray) {
        need(dst.size)
        bytes.copyInto(dst, 0, pos, pos + dst.size)
        pos += dst.size
    }

    private fun getBits(n: Int): Long {
        need(n)
        var v = 0L
        repeat(n) { v = (v shl 8) or (bytes[pos++].toLong() and 0xFF) }
        return v
    }

    public fun getShort(): Short = getBits(2).toShort()
    public fun getInt(): Int = getBits(4).toInt()
    public fun getLong(): Long = getBits(8)
    public fun getFloat(): Float = Float.fromBits(getInt())
    public fun getDouble(): Double = Double.fromBits(getLong())

    public fun put(b: Byte) {
        need(1)
        bytes[pos++] = b
    }

    public fun put(src: ByteArray) {
        need(src.size)
        src.copyInto(bytes, pos)
        pos += src.size
    }

    private fun putBits(v: Long, n: Int) {
        need(n)
        for (i in n - 1 downTo 0) bytes[pos++] = (v ushr (8 * i)).toByte()
    }

    public fun putShort(v: Short): Unit = putBits(v.toLong(), 2)
    public fun putInt(v: Int): Unit = putBits(v.toLong(), 4)
    public fun putLong(v: Long): Unit = putBits(v, 8)
    public fun putFloat(v: Float): Unit = putInt(v.toRawBits())
    public fun putDouble(v: Double): Unit = putLong(v.toRawBits())
}

internal fun emptyStatus(status: RustCallStatus) {
    status.code = UNIFFI_CALL_SUCCESS
    status.errorBuf.capacity = 0u
    status.errorBuf.len = 0u
    status.errorBuf.data = null
}

/** Copies the bytes out of a RustBuffer that Rust handed over, then frees it. */
internal fun takeRustBuffer(buf: RustBufferByValue): ByteArray {
    val bytes = buf.useContents {
        val d = data
        if (d == null || len == 0uL) ByteArray(0) else d.reinterpret<ByteVar>().readBytes(len.toInt())
    }
    memScoped {
        val status = alloc<RustCallStatus>()
        emptyStatus(status)
        dev.streamdl.corebridge.ffi.ffi_stremio_bridge_rustbuffer_free(buf, status.ptr)
    }
    return bytes
}

/** A new RustBuffer (Rust's from now on) with the first `len` bytes of `bytes`. */
internal fun rustBufferFromBytes(bytes: ByteArray, len: Int = bytes.size): RustBufferByValue =
    if (len == 0) {
        uniffiRustCall { st -> dev.streamdl.corebridge.ffi.ffi_stremio_bridge_rustbuffer_from_bytes(cValue<ForeignBytes> { this.len = 0; data = null }, st) }
    } else {
        bytes.usePinned { pinned ->
            val foreign = cValue<ForeignBytes> {
                this.len = len
                data = pinned.addressOf(0).reinterpret()
            }
            uniffiRustCall { st -> dev.streamdl.corebridge.ffi.ffi_stremio_bridge_rustbuffer_from_bytes(foreign, st) }
        }
    }

// ---- Converters --------------------------------------------------------------------------------

public interface FfiConverter<KotlinType, FfiType> {
    public fun lift(value: FfiType): KotlinType
    public fun lower(value: KotlinType): FfiType
    public fun read(buf: ByteBuffer): KotlinType
    public fun allocationSize(value: KotlinType): ULong
    public fun write(value: KotlinType, buf: ByteBuffer)

    public fun lowerIntoRustBuffer(value: KotlinType): RustBufferByValue {
        val bytes = ByteArray(allocationSize(value).toInt())
        val buf = ByteBuffer(bytes)
        write(value, buf)
        return rustBufferFromBytes(bytes, buf.position())
    }

    public fun liftFromRustBuffer(rbuf: RustBufferByValue): KotlinType {
        val buf = ByteBuffer(takeRustBuffer(rbuf))
        val item = read(buf)
        if (buf.hasRemaining()) throw RuntimeException("junk remaining in buffer after lifting, something is very wrong!!")
        return item
    }
}

public interface FfiConverterRustBuffer<KotlinType> : FfiConverter<KotlinType, RustBufferByValue> {
    override fun lift(value: RustBufferByValue): KotlinType = liftFromRustBuffer(value)
    override fun lower(value: KotlinType): RustBufferByValue = lowerIntoRustBuffer(value)
}

public object FfiConverterInt : FfiConverter<Int, Int> {
    override fun lift(value: Int): Int = value
    override fun read(buf: ByteBuffer): Int = buf.getInt()
    override fun lower(value: Int): Int = value
    override fun allocationSize(value: Int): ULong = 4UL
    override fun write(value: Int, buf: ByteBuffer): Unit = buf.putInt(value)
}

public object FfiConverterUInt : FfiConverter<UInt, Int> {
    override fun lift(value: Int): UInt = value.toUInt()
    override fun read(buf: ByteBuffer): UInt = lift(buf.getInt())
    override fun lower(value: UInt): Int = value.toInt()
    override fun allocationSize(value: UInt): ULong = 4UL
    override fun write(value: UInt, buf: ByteBuffer): Unit = buf.putInt(value.toInt())
}

public object FfiConverterLong : FfiConverter<Long, Long> {
    override fun lift(value: Long): Long = value
    override fun read(buf: ByteBuffer): Long = buf.getLong()
    override fun lower(value: Long): Long = value
    override fun allocationSize(value: Long): ULong = 8UL
    override fun write(value: Long, buf: ByteBuffer): Unit = buf.putLong(value)
}

public object FfiConverterULong : FfiConverter<ULong, Long> {
    override fun lift(value: Long): ULong = value.toULong()
    override fun read(buf: ByteBuffer): ULong = lift(buf.getLong())
    override fun lower(value: ULong): Long = value.toLong()
    override fun allocationSize(value: ULong): ULong = 8UL
    override fun write(value: ULong, buf: ByteBuffer): Unit = buf.putLong(value.toLong())
}

public object FfiConverterFloat : FfiConverter<Float, Float> {
    override fun lift(value: Float): Float = value
    override fun read(buf: ByteBuffer): Float = buf.getFloat()
    override fun lower(value: Float): Float = value
    override fun allocationSize(value: Float): ULong = 4UL
    override fun write(value: Float, buf: ByteBuffer): Unit = buf.putFloat(value)
}

public object FfiConverterDouble : FfiConverter<Double, Double> {
    override fun lift(value: Double): Double = value
    override fun read(buf: ByteBuffer): Double = buf.getDouble()
    override fun lower(value: Double): Double = value
    override fun allocationSize(value: Double): ULong = 8UL
    override fun write(value: Double, buf: ByteBuffer): Unit = buf.putDouble(value)
}

public object FfiConverterBoolean : FfiConverter<Boolean, Byte> {
    override fun lift(value: Byte): Boolean = value.toInt() != 0
    override fun read(buf: ByteBuffer): Boolean = lift(buf.get())
    override fun lower(value: Boolean): Byte = if (value) 1.toByte() else 0.toByte()
    override fun allocationSize(value: Boolean): ULong = 1UL
    override fun write(value: Boolean, buf: ByteBuffer): Unit = buf.put(lower(value))
}

/** Strings cross as plain UTF-8 in their own RustBuffer; inside a buffer with a length first. */
public object FfiConverterString : FfiConverter<String, RustBufferByValue> {
    override fun lift(value: RustBufferByValue): String = takeRustBuffer(value).decodeToString()

    override fun read(buf: ByteBuffer): String {
        val bytes = ByteArray(buf.getInt())
        buf.get(bytes)
        return bytes.decodeToString()
    }

    // Lone surrogates are an error, as with the JVM's encoder (CodingErrorAction.REPORT).
    private fun toUtf8(value: String): ByteArray = value.encodeToByteArray(throwOnInvalidSequence = true)

    override fun lower(value: String): RustBufferByValue = rustBufferFromBytes(toUtf8(value))

    override fun allocationSize(value: String): ULong = 4UL + value.length.toULong() * 3UL

    override fun write(value: String, buf: ByteBuffer) {
        val bytes = toUtf8(value)
        buf.putInt(bytes.size)
        buf.put(bytes)
    }
}

public object FfiConverterByteArray : FfiConverterRustBuffer<ByteArray> {
    override fun read(buf: ByteBuffer): ByteArray {
        val bytes = ByteArray(buf.getInt())
        buf.get(bytes)
        return bytes
    }

    override fun allocationSize(value: ByteArray): ULong = 4UL + value.size.toULong()

    override fun write(value: ByteArray, buf: ByteBuffer) {
        buf.putInt(value.size)
        buf.put(value)
    }
}

// ---- Calls -------------------------------------------------------------------------------------

internal const val UNIFFI_CALL_SUCCESS: Byte = 0
internal const val UNIFFI_CALL_ERROR: Byte = 1
internal const val UNIFFI_CALL_UNEXPECTED_ERROR: Byte = 2

public interface UniffiRustCallStatusErrorHandler<E> {
    public fun lift(error_buf: RustBufferByValue): E
}

internal object UniffiNullRustCallStatusErrorHandler : UniffiRustCallStatusErrorHandler<InternalException> {
    override fun lift(error_buf: RustBufferByValue): InternalException {
        takeRustBuffer(error_buf)
        return InternalException("Unexpected CALL_ERROR")
    }
}

internal fun <E : kotlin.Exception> uniffiCheckCallStatus(errorHandler: UniffiRustCallStatusErrorHandler<E>, status: UniffiStatus) {
    val s = status.pointed
    when (s.code) {
        UNIFFI_CALL_SUCCESS -> return
        UNIFFI_CALL_ERROR -> throw errorHandler.lift(s.errorBuf.readValue())
        UNIFFI_CALL_UNEXPECTED_ERROR -> {
            if (s.errorBuf.len > 0uL) throw InternalException(FfiConverterString.lift(s.errorBuf.readValue()))
            throw InternalException("Rust panic")
        }
        else -> throw InternalException("Unknown rust call status: ${s.code}")
    }
}

internal inline fun <U, E : kotlin.Exception> uniffiRustCallWithError(
    errorHandler: UniffiRustCallStatusErrorHandler<E>,
    callback: (UniffiStatus) -> U,
): U = memScoped {
    val status = alloc<RustCallStatus>()
    emptyStatus(status)
    val result = callback(status.ptr)
    uniffiCheckCallStatus(errorHandler, status.ptr)
    result
}

internal inline fun <U> uniffiRustCall(callback: (UniffiStatus) -> U): U =
    uniffiRustCallWithError(UniffiNullRustCallStatusErrorHandler, callback)

/** A foreign (Kotlin) method called by Rust: its result or error goes into `callStatus`. */
internal inline fun <T> uniffiTraitInterfaceCall(callStatus: UniffiStatus, makeCall: () -> T, writeReturn: (T) -> Unit) {
    try {
        writeReturn(makeCall())
    } catch (e: kotlin.Exception) {
        val s = callStatus.pointed
        s.code = UNIFFI_CALL_UNEXPECTED_ERROR
        val msg = FfiConverterString.lower(e.toString())
        msg.useContents {
            s.errorBuf.capacity = capacity
            s.errorBuf.len = len
            s.errorBuf.data = data
        }
    }
}

// ---- Handles -----------------------------------------------------------------------------------

/** Kotlin objects handed to Rust as 64-bit handles: odd numbers from 1, as in the JVM file. */
internal class UniffiHandleMap<T : Any> {
    private val lock = SynchronizedObject()
    private val map = HashMap<Long, T>()
    private var next = 1L

    val size: Int get() = synchronized(lock) { map.size }

    fun insert(obj: T): Long = synchronized(lock) {
        val handle = next
        next += 2L
        map[handle] = obj
        handle
    }

    fun clone(handle: Long): Long = insert(get(handle))

    fun get(handle: Long): T = synchronized(lock) { map[handle] } ?: throw InternalException("UniffiHandleMap.get: Invalid handle")

    fun remove(handle: Long): T = synchronized(lock) { map.remove(handle) } ?: throw InternalException("UniffiHandleMap: Invalid handle")
}

/** The parts of java.util.concurrent's atomics the Bridge class uses. */
internal class AtomicLong(initial: Long) {
    private val lock = SynchronizedObject()
    private var value = initial
    fun get(): Long = synchronized(lock) { value }
    fun compareAndSet(expect: Long, update: Long): Boolean = synchronized(lock) {
        if (value != expect) false else { value = update; true }
    }
    fun decrementAndGet(): Long = synchronized(lock) { --value }
}

internal class AtomicBoolean(initial: Boolean) {
    private val lock = SynchronizedObject()
    private var value = initial
    fun get(): Boolean = synchronized(lock) { value }
    fun compareAndSet(expect: Boolean, update: Boolean): Boolean = synchronized(lock) {
        if (value != expect) false else { value = update; true }
    }
}

public fun interface Runnable {
    public fun run()
}

/**
 * Frees Rust objects. The JVM file also frees them when the Kotlin object is collected; here only
 * `destroy()` does (the app keeps its one Bridge for the life of the process).
 */
public interface UniffiCleaner {
    public interface Cleanable {
        public fun clean()
    }

    public fun register(value: Any, cleanUpTask: Runnable): Cleanable

    public companion object {
        internal fun create(): UniffiCleaner = object : UniffiCleaner {
            override fun register(value: Any, cleanUpTask: Runnable): Cleanable = object : Cleanable {
                private val done = AtomicBoolean(false)
                override fun clean() {
                    if (done.compareAndSet(false, true)) cleanUpTask.run()
                }
            }
        }
    }
}

// ---- Async -------------------------------------------------------------------------------------

internal const val UNIFFI_RUST_FUTURE_POLL_READY: Byte = 0

internal val uniffiContinuationHandleMap = UniffiHandleMap<CancellableContinuation<Byte>>()

// Called by Rust (any thread) when the future can make progress.
internal val uniffiRustFutureContinuationCallbackImpl: UniffiRustFutureContinuationCallback =
    staticCFunction { data: ULong, pollResult: Byte ->
        uniffiContinuationHandleMap.remove(data.toLong()).resume(pollResult)
    }

internal suspend fun <T, F, E : kotlin.Exception> uniffiRustCallAsync(
    rustFuture: Long,
    pollFunc: (Long, UniffiRustFutureContinuationCallback, Long) -> Unit,
    completeFunc: (Long, UniffiStatus) -> F,
    freeFunc: (Long) -> Unit,
    liftFunc: (F) -> T,
    errorHandler: UniffiRustCallStatusErrorHandler<E>,
): T {
    try {
        do {
            val pollResult = suspendCancellableCoroutine<Byte> { continuation ->
                pollFunc(rustFuture, uniffiRustFutureContinuationCallbackImpl, uniffiContinuationHandleMap.insert(continuation))
            }
        } while (pollResult != UNIFFI_RUST_FUTURE_POLL_READY)
        return liftFunc(uniffiRustCallWithError(errorHandler) { status -> completeFunc(rustFuture, status) })
    } finally {
        freeFunc(rustFuture)
    }
}

// ---- Callback interfaces -----------------------------------------------------------------------

public abstract class FfiConverterCallbackInterface<CallbackInterface : Any> : FfiConverter<CallbackInterface, Long> {
    internal val handleMap = UniffiHandleMap<CallbackInterface>()

    internal fun drop(handle: Long) {
        handleMap.remove(handle)
    }

    override fun lift(value: Long): CallbackInterface = handleMap.get(value)
    override fun read(buf: ByteBuffer): CallbackInterface = lift(buf.getLong())
    override fun lower(value: CallbackInterface): Long = handleMap.insert(value)
    override fun allocationSize(value: CallbackInterface): ULong = 8UL
    override fun write(value: CallbackInterface, buf: ByteBuffer): Unit = buf.putLong(lower(value))
}

/**
 * `EventListener`'s vtable. Kotlin/Native callbacks cannot take a C struct by value, so
 * `on_event` goes through the C trampoline of stremio_bridge.def, which passes the RustBuffer
 * by pointer. One trampoline per callback method with a by-value struct; today there is one.
 */
internal object uniffiCallbackInterfaceEventListener {
    fun register(lib: UniffiLib) {
        streamdl_register_event_listener(
            staticCFunction { handle: ULong, event: CPointer<RustBuffer>?, status: CPointer<RustCallStatus>? ->
                val callStatus = status!!
                val buf = event!!.pointed.readValue()
                uniffiTraitInterfaceCall(
                    callStatus,
                    {
                        val obj = FfiConverterTypeEventListener.handleMap.get(handle.toLong())
                        obj.onEvent(FfiConverterTypeCoreEvent.lift(buf))
                    },
                    { _: Unit -> },
                )
            },
            staticCFunction { handle: ULong -> FfiConverterTypeEventListener.drop(handle.toLong()) },
            staticCFunction { handle: ULong -> FfiConverterTypeEventListener.handleMap.clone(handle.toLong()).toULong() },
        )
    }
}

/**
 * `PickedFolders` is Android's: folders behind the system's folder picker. On the iPhone downloads are
 * in the app's own folder and the bridge is made without it (`Bridge(config, listener)`, never
 * `withFolders`), so Rust gets no vtable for it. Using it here takes one trampoline for each method.
 */
internal object uniffiCallbackInterfacePickedFolders {
    @Suppress("UNUSED_PARAMETER")
    fun register(lib: UniffiLib) = Unit
}
