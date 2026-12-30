package dev.streamdl.app.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async

// Subtitle files are shown beside the video, not as tracks of it. Media3 takes such files only when a video is opened: for one
// that is chosen later the film would have to be opened and loaded again, and a film waits for a file that is slow.

/** What a subtitle file says, by the time in the film. */
@OptIn(UnstableApi::class)
internal class SubtitleLines(cues: List<CuesWithTiming>, replaces: Boolean) {
    private class Line(val cues: List<Cue>, val fromUs: Long, val toUs: Long)

    private val lines: List<Line>

    /** Where something comes or goes. */
    private val changes: LongArray

    init {
        val sorted = cues.filter { it.startTimeUs != C.TIME_UNSET }.sortedBy { it.startTimeUs }
        lines = sorted.mapIndexed { i, line ->
            val next = sorted.getOrNull(i + 1)?.startTimeUs ?: Long.MAX_VALUE
            // (One that does not say how long it stands: until the next.)
            val end = if (line.endTimeUs == C.TIME_UNSET) next else line.endTimeUs
            Line(line.cues, line.startTimeUs, if (replaces) minOf(end, next) else end)
        }.filter { it.toUs > it.fromUs }
        changes = lines.flatMap { listOf(it.fromUs, it.toUs) }.distinct().sorted().toLongArray()
    }

    val isEmpty get() = lines.isEmpty()

    /** The number of the change that came last before [timeUs]; -1: none yet. What is shown stays the same until it is another one. */
    fun changeAt(timeUs: Long): Int = changes.binarySearch(timeUs).let { if (it >= 0) it else -it - 2 }

    /** What stands from [change] on. */
    fun shownFrom(change: Int): List<Cue> {
        val at = changes.getOrNull(change) ?: return emptyList()
        return lines.filter { at >= it.fromUs && at < it.toUs }.flatMap { it.cues }
    }
}

/** Shows a subtitle file in the place of the video's own subtitles. One for each player; main thread only. */
@OptIn(UnstableApi::class)
internal class SideSubtitles {
    private var output: TextOutput? = null
    private var renderer: Renderer? = null

    /** What is shown now. */
    private var lines: SubtitleLines? = null

    /** Null: none, and the video's own can be seen again. */
    fun show(player: ExoPlayer, lines: SubtitleLines?) {
        if (this.lines === lines) return
        this.lines = lines
        renderer?.let { player.createMessage(it).setType(SHOW).setPayload(lines).send() }
        if (lines == null) output?.onCues(CueGroup.EMPTY_TIME_ZERO)
    }

    /** What the renderer of the video's own subtitles writes to: they do not wipe away the file that is shown. */
    fun own(output: TextOutput): TextOutput {
        this.output = output
        return object : TextOutput {
            @Deprecated("Deprecated in Java")
            override fun onCues(cues: List<Cue>) {
                @Suppress("DEPRECATION")
                if (lines == null) output.onCues(cues)
            }

            override fun onCues(cueGroup: CueGroup) {
                if (lines == null) output.onCues(cueGroup)
            }
        }
    }

    /** It has the clock of the film. [delayMs]: so much later than the file says. */
    fun renderer(output: TextOutput, looper: Looper, delayMs: () -> Int): Renderer = Side(output, Handler(looper), delayMs).also { renderer = it }

    /** (A renderer of no type is always on. It runs in the thread that plays.) */
    private inner class Side(private val output: TextOutput, private val main: Handler, private val delayMs: () -> Int) : NoSampleRenderer() {
        private var mine: SubtitleLines? = null
        private var said = NOTHING
        private var offsetUs = 0L

        override fun getName() = "SideSubtitles"

        override fun handleMessage(messageType: Int, message: Any?) {
            if (messageType != SHOW) return super.handleMessage(messageType, message)
            mine = message as SubtitleLines?
            said = NOTHING
        }

        override fun onRendererOffsetChanged(offsetUs: Long) {
            this.offsetUs = offsetUs
        }

        override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
            said = NOTHING
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            val lines = mine ?: return
            val timeUs = positionUs - offsetUs - delayMs() * 1000L
            val change = lines.changeAt(timeUs)
            if (change == said) return
            said = change
            val shown = CueGroup(lines.shownFrom(change), timeUs)
            main.post { if (this@SideSubtitles.lines === lines) output.onCues(shown) }
        }
    }

    private companion object {
        const val SHOW = Renderer.MSG_CUSTOM_BASE + 1
        const val NOTHING = -2
    }
}

/** Fetches subtitle files and reads them, each once. Main thread only. */
@OptIn(UnstableApi::class)
internal class SubtitleFiles(private val context: Context, private val scope: CoroutineScope) {
    private val asked = HashMap<MediaItem.SubtitleConfiguration, Deferred<SubtitleLines?>>()

    /** Null: it is not to be had, or there is nothing in it. */
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    fun get(file: MediaItem.SubtitleConfiguration): Deferred<SubtitleLines?> {
        asked[file]?.let { if (!it.isCompleted || it.getCompletionExceptionOrNull() == null && it.getCompleted() != null) return it }
        return scope.async(Dispatchers.IO) {
            // (Never with its address, which can hold a key.)
            try {
                read(file).takeIf { !it.isEmpty }
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null // not a subtitle file, whatever it is
            }
        }.also { asked[file] = it }
    }

    fun forget() {
        asked.values.forEach { it.cancel() }
        asked.clear()
    }

    private fun read(file: MediaItem.SubtitleConfiguration): SubtitleLines {
        val bytes = unpacked(load(file))
        val format = Format.Builder().setSampleMimeType(typeOf(bytes) ?: file.mimeType).build()
        val parsers = DefaultSubtitleParserFactory()
        val parser = parsers.create(format)
        val cues = ArrayList<CuesWithTiming>()
        parser.parse(bytes, SubtitleParser.OutputOptions.allCues()) { cues += it }
        return SubtitleLines(cues, replaces = parsers.getCueReplacementBehavior(format) == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE)
    }

    /** Without the request headers of the stream: they are none of the business of a subtitle server. */
    private fun load(file: MediaItem.SubtitleConfiguration): ByteArray {
        val source = subtitleSource(context)
        val out = ByteArrayOutputStream()
        try {
            source.open(DataSpec(file.uri))
            val piece = ByteArray(32 * 1024)
            while (true) {
                val n = source.read(piece, 0, piece.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(piece, 0, n)
                if (out.size() > MOST_BYTES) throw IOException("too large")
            }
        } finally {
            runCatching { source.close() }
        }
        return out.toByteArray()
    }

    private fun unpacked(bytes: ByteArray): ByteArray {
        if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return bytes
        return GZIPInputStream(bytes.inputStream()).use { zipped ->
            val out = ByteArrayOutputStream()
            val piece = ByteArray(32 * 1024)
            while (true) {
                val n = zipped.read(piece)
                if (n < 0) break
                out.write(piece, 0, n)
                if (out.size() > MOST_BYTES) throw IOException("too large")
            }
            out.toByteArray()
        }
    }

    private companion object {
        const val MOST_BYTES = 10 * 1024 * 1024

        /** What it is by its first line: many links do not say it. */
        fun typeOf(bytes: ByteArray): String? {
            val start = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n')
            return when {
                start.startsWith("WEBVTT") -> MimeTypes.TEXT_VTT
                start.startsWith("[Script Info]", ignoreCase = true) -> MimeTypes.TEXT_SSA
                else -> null
            }
        }
    }
}
