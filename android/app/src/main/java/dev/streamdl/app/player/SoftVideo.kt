package dev.streamdl.app.player

import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/** cpp/film.cpp: FFmpeg decodes, the graphics chip draws. */
internal object Film {
    /** Not there: a build without native code, or another FFmpeg than the one it is made for. */
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("streamdl_film")
            isThere()
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    const val AGAIN = -1
    const val END = -2
    const val DAMAGED = -3

    private external fun isThere(): Boolean
    external fun open(codec: String, extra: ByteArray?, threads: Int, grain: Boolean, small: Boolean): Long
    external fun close(film: Long)
    external fun flush(film: Long)

    /** 0: everything. 1, 2: edges of blocks are not smoothed, first only in every other picture. [skip]: those are left out. */
    external fun speed(film: Long, step: Int, skip: Boolean)
    external fun send(film: Long, data: ByteBuffer?, size: Int, timeUs: Long): Int
    external fun receive(film: Long, out: LongArray): Int
    external fun free(picture: Long)
    external fun draw(film: Long, surface: Surface, picture: Long, atNs: Long, turned: Int): Boolean
    external fun letGo(film: Long)
}

/** What FFmpeg calls the kinds of video that are in the app's build of it. */
private val CODECS = mapOf(
    MimeTypes.VIDEO_H264 to "h264",
    MimeTypes.VIDEO_H265 to "hevc",
    MimeTypes.VIDEO_AV1 to "libdav1d",
    MimeTypes.VIDEO_VP9 to "vp9",
    MimeTypes.VIDEO_VP8 to "vp8",
    MimeTypes.VIDEO_MPEG2 to "mpeg2video",
    MimeTypes.VIDEO_MPEG to "mpegvideo",
)

@OptIn(UnstableApi::class)
internal class SoftVideoException(message: String) : DecoderException(message)

/** Decodes on the processor what no chip of the device takes ([OnTheProcessor]). */
@OptIn(UnstableApi::class)
internal class SoftVideoRenderer(allowedJoiningTimeMs: Long, handler: Handler, listener: VideoRendererEventListener, maxDroppedToNotify: Int) :
    DecoderVideoRenderer(allowedJoiningTimeMs, handler, listener, maxDroppedToNotify) {
    private var decoder: SoftVideoDecoder? = null
    private val pace = Pace(last = 4)
    private var positionUs = 0L
    private var positionAtNs = 0L
    private var speed = 1f
    private var failed = 0

    override fun getName() = "SoftVideo"

    override fun supportsFormat(format: Format): Int = when {
        format.sampleMimeType !in CODECS -> RendererCapabilities.create(if (MimeTypes.isVideo(format.sampleMimeType)) C.FORMAT_UNSUPPORTED_SUBTYPE else C.FORMAT_UNSUPPORTED_TYPE)
        format.cryptoType != C.CRYPTO_TYPE_NONE -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)
        else -> RendererCapabilities.create(C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_NOT_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED)
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, SoftVideoException> =
        SoftVideoDecoder(format, pace.step).also { decoder = it }

    override fun releaseDecoder() {
        super.releaseDecoder()
        decoder = null
    }

    override fun setDecoderOutputMode(outputMode: Int) = Unit

    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) {
        speed = currentPlaybackSpeed
        super.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
        pace.restart(System.nanoTime() / 1_000_000)
    }

    override fun onStarted() {
        super.onStarted()
        pace.restart(System.nanoTime() / 1_000_000)
    }

    /** Not before some pictures are ahead: the first seconds are the hardest for a slow device. Once it plays that is [Pace]'s business. */
    override fun isReady(): Boolean =
        super.isReady() && (state == STATE_STARTED || (decoder?.run { ahead * 2 >= room } ?: true) || hasReadStreamToEnd() || !isSourceReady)

    /** The surface is given back before the player goes on: it may be gone then, or a chip's turn, or of another size. */
    override fun handleMessage(messageType: Int, message: Any?) {
        if (messageType == MSG_SET_VIDEO_OUTPUT || messageType == MSG_SET_VIDEO_OUTPUT_RESOLUTION) decoder?.letGo()
        super.handleMessage(messageType, message)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        this.positionUs = positionUs
        positionAtNs = System.nanoTime() - (SystemClock.elapsedRealtime() * 1000 - elapsedRealtimeUs) * 1000
        super.render(positionUs, elapsedRealtimeUs)
    }

    override fun dropOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        keepUp(outputBuffer)
        super.dropOutputBuffer(outputBuffer)
    }

    private fun keepUp(picture: VideoDecoderOutputBuffer) {
        val decoder = decoder ?: return
        if (state != STATE_STARTED || !pace.picture(picture.timeUs - positionUs, decoder.ahead, decoder.room, positionAtNs / 1_000_000)) return
        decoder.step = pace.step
        Log.i("StreamDL", "player: the decoder leaves out more or less, step ${pace.step}")
    }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        keepUp(outputBuffer)
        // The player calls up to 30 ms before the time: the screen gets the exact one.
        val inUs = ((outputBuffer.timeUs - positionUs) / speed).toLong()
        val at = if (state == STATE_STARTED && inUs > 0) positionAtNs + inUs * 1000 else 0
        try {
            // (One picture alone is no reason to stop: the surface may be about to go, or the graphics chip begins anew.)
            if (!surface.isValid || decoder?.draw(outputBuffer, surface, at) != false) failed = 0
            else if (++failed == TRIES) throw SoftVideoException("The pictures cannot be drawn.")
        } finally {
            outputBuffer.release()
        }
    }

    private companion object {
        const val TRIES = 24
    }
}

/**
 * FFmpeg on a thread of its own. It is as many pictures ahead as [MEMORY] holds: a scene that is hard for a moment is taken from
 * what was decoded in an easy one.
 */
@OptIn(UnstableApi::class)
private class SoftVideoDecoder(private val format: Format, @Volatile var step: Int) :
    Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, SoftVideoException> {
    private val codec = CODECS.getValue(format.sampleMimeType!!)
    /** As wide as it is to be seen: the pixels of a DVD are not square. (A damaged file may say anything.) */
    private val stretch = format.pixelWidthHeightRatio.takeIf { it > 0.1f && it < 10 } ?: 1f
    private val turned = Math.floorMod(format.rotationDegrees, 360).let { if (it % 90 == 0) it else 0 }
    private val film = open()

    private val lock = Object()
    private val free = ArrayDeque<DecoderInputBuffer>()
    private var given: DecoderInputBuffer? = null // that the renderer has, still empty
    private val waiting = ArrayDeque<DecoderInputBuffer>()
    private val ready = ArrayDeque<VideoDecoderOutputBuffer>()
    private val pictures = HashSet<VideoDecoderOutputBuffer>() // that exist, ready or with the renderer
    private var most = 4
    private var flushed = false
    private var released = false
    private var failure: SoftVideoException? = null
    private var startUs = C.TIME_UNSET
    private var skipped = 0
    private var onInput: Runnable? = null
    private var onOutput: Runnable? = null
    private var executor: Executor? = null
    private val thread = Thread(::run, "StreamDL:film")

    init {
        if (film == 0L) throw SoftVideoException("FFmpeg does not open $codec.")
        repeat(INPUTS) { free += DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT, PADDING) }
        thread.start()
    }

    /** FFmpeg's threads get the priority of the one that makes them. The player's own is above all: drawing and sound go before decoding. */
    private fun open(): Long {
        val before = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(PRIORITY)
        try {
            return Film.open(codec, extraData(format), THREADS, grain = Process.is64Bit(), small = format.width in 1..2048)
        } finally {
            Process.setThreadPriority(before)
        }
    }

    override fun getName() = "film-$codec"

    override fun setCallback(callback: Decoder.Callback, executor: Executor) = synchronized(lock) {
        onInput = Runnable(callback::onInputBufferAvailable)
        onOutput = Runnable(callback::onOutputBufferAvailable)
        this.executor = executor
    }

    override fun setOutputStartTimeUs(outputStartTimeUs: Long) = synchronized(lock) { startUs = outputStartTimeUs }

    override fun dequeueInputBuffer(): DecoderInputBuffer? = synchronized(lock) {
        failure?.let { throw it }
        free.pollFirst().also { given = it }
    }

    override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) = synchronized(lock) {
        failure?.let { throw it }
        given = null
        waiting += inputBuffer
        lock.notifyAll()
    }

    override fun dequeueOutputBuffer(): VideoDecoderOutputBuffer? = synchronized(lock) {
        failure?.let { throw it }
        ready.pollFirst()
    }

    override fun flush() = synchronized(lock) {
        flushed = true
        skipped = 0
        // (The renderer forgets it at a jump: without this there is none left after some jumps while the film loads.)
        given?.let(::giveBack)
        given = null
        while (waiting.isNotEmpty()) giveBack(waiting.removeFirst())
        while (ready.isNotEmpty()) ready.removeFirst().release()
        lock.notifyAll()
    }

    override fun release() {
        synchronized(lock) {
            released = true
            lock.notifyAll()
        }
        thread.join()
        // (Also the one that the renderer has: it does not give it back.)
        pictures.toList().forEach(::free)
        Film.close(film)
    }

    fun draw(picture: VideoDecoderOutputBuffer, surface: Surface, atNs: Long) = Film.draw(film, surface, picture.decoderPrivate, atNs, turned)

    fun letGo() = Film.letGo(film)

    /** How many places there are for pictures that wait for their time, beside the one that is next. */
    val room: Int get() = synchronized(lock) { most - 1 }

    /** How many of them are full; all, if it is not the decoder that is waited for. */
    val ahead: Int get() = synchronized(lock) { if (waiting.isEmpty()) most - 1 else ready.size }

    private fun giveBack(input: DecoderInputBuffer) {
        input.clear()
        free += input
    }

    private fun free(picture: VideoDecoderOutputBuffer) = synchronized(lock) {
        if (pictures.remove(picture)) {
            Film.free(picture.decoderPrivate)
            lock.notifyAll()
        }
    }

    private fun run() {
        Process.setThreadPriority(PRIORITY)
        val picture = LongArray(5)
        var set = 0
        var skips = false
        var count = 0
        var ended = false
        try {
            while (true) {
                // (There must be room for one picture at least: FFmpeg may want to give one before it takes more.)
                val input = synchronized(lock) {
                    while (!released && !flushed && (waiting.isEmpty() || pictures.size >= most)) lock.wait()
                    if (released) return
                    if (flushed) null else waiting.removeFirst()
                }
                if (input == null) {
                    Film.flush(film)
                    ended = false
                    synchronized(lock) { flushed = false }
                    continue
                }
                val last = input.isEndOfStream
                // (After a jump nobody sees what comes before the place: only what others are made from is decoded.)
                val unseen = !last && synchronized(lock) { startUs != C.TIME_UNSET && input.timeUs < startUs }
                val skip = unseen || step >= 4 || step == 3 && ++count % 2 == 0
                if (set != step || skips != skip) Film.speed(film, step.also { set = it }, skip.also { skips = it })
                if (!ended) {
                    while (true) {
                        val sent = if (last) Film.send(film, null, 0, 0) else Film.send(film, input.data!!, input.data!!.limit(), input.timeUs)
                        if (sent != Film.AGAIN) {
                            if (sent < 0 && sent != Film.DAMAGED) throw SoftVideoException("FFmpeg takes no more ($sent).")
                            break
                        }
                        // (It can want both: VP9 has pictures that nobody sees.)
                        if (!take(picture) && synchronized(lock) { flushed || released }) break
                    }
                    ended = last
                }
                synchronized(lock) {
                    if (!last) giveBack(input)
                    executor?.execute(onInput!!)
                }
                // All that is there now: one at a time, or several where the decoder works on many at once.
                while (take(picture)) Unit
                if (last) {
                    synchronized(lock) {
                        giveBack(input)
                        if (!flushed) give(VideoDecoderOutputBuffer(::free).apply { addFlag(C.BUFFER_FLAG_END_OF_STREAM) })
                    }
                }
            }
        } catch (e: Throwable) {
            synchronized(lock) {
                failure = e as? SoftVideoException ?: SoftVideoException("The decoder stopped: $e")
                executor?.execute(onOutput!!)
            }
        }
    }

    /** Takes one picture from FFmpeg, when there is room for it. False: there is none now (or it is not wanted any more). */
    private fun take(out: LongArray): Boolean {
        synchronized(lock) {
            while (!released && !flushed && pictures.size >= most) lock.wait()
            if (released || flushed) return false
        }
        when (val result = Film.receive(film, out)) {
            0 -> Unit
            Film.DAMAGED -> return true
            Film.AGAIN, Film.END -> return false
            else -> throw SoftVideoException("FFmpeg gives no pictures ($result).")
        }
        synchronized(lock) {
            most = (MEMORY / out[4].coerceAtLeast(1)).toInt().coerceIn(3, 16)
            val picture = VideoDecoderOutputBuffer(::free).apply {
                decoderPrivate = out[0]
                init(out[1], C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null)
                format = this@SoftVideoDecoder.format
                val wide = (out[2] * stretch).roundToInt()
                if (turned % 180 == 0) initForPrivateFrame(wide, out[3].toInt()) else initForPrivateFrame(out[3].toInt(), wide)
            }
            pictures += picture
            if (flushed || startUs != C.TIME_UNSET && out[1] < startUs) {
                skipped++
                picture.release()
            } else {
                picture.skippedOutputBufferCount = skipped
                skipped = 0
                give(picture)
            }
        }
        return true
    }

    private fun give(picture: VideoDecoderOutputBuffer) {
        ready += picture
        executor?.execute(onOutput!!)
    }

    private companion object {
        const val INPUTS = 8

        /** One more than can work at a time: with several pictures at once one of them often waits for another. */
        val THREADS = (Runtime.getRuntime().availableProcessors() + 1).coerceAtMost(16)
        const val PRIORITY = Process.THREAD_PRIORITY_URGENT_DISPLAY // after the menus, before downloads
        const val PADDING = 64            // AV_INPUT_BUFFER_PADDING_SIZE
        const val MEMORY = 64L shl 20

        /** Only these two are not described by the stream itself. */
        fun extraData(format: Format): ByteArray? = when (format.sampleMimeType) {
            MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265 -> format.initializationData.takeIf { it.isNotEmpty() }?.reduce(ByteArray::plus)
            else -> null
        }
    }
}
