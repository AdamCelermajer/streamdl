package dev.streamdl.app.player

import android.content.Context
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.live.OpenedAs
import dev.streamdl.app.live.PLAYLIST_TEXT_BYTES
import dev.streamdl.app.live.openedAs
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.SharedPrefsStore
import dev.streamdl.app.torrents.isTorrentAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val TAG = "StreamDL"

/** The step of the controller's rewind / fast-forward buttons and of a double tap on a side. */
internal const val SEEK_STEP_MS = 10_000L

private const val SEEK_TOLERANCE_US = 2_000_000L

/** How long a server may take to accept the connection, and to send the next bytes. */
private const val HTTP_TIMEOUT_MS = 30_000

/** A server that is there accepts the connection in a moment. */
private const val CONNECT_TIMEOUT_MS = 10_000

/** For subtitle files: the video waits for the one that is shown. */
private const val SUBTITLE_TIMEOUT_MS = 5_000

/**
 * The same for a torrent the app fetches itself (an address on this device): the core answers
 * when bytes have arrived, or after a minute without any (`Rules::silence` in rust/bridge/src/torrents).
 */
private const val TORRENT_TIMEOUT_MS = 75_000

/**
 * Media3's renderers, plus FFmpeg ones for what the device cannot decode itself.
 *
 * The device's own decoders (MediaCodec, hardware where there is one) come first and are used
 * whenever they take the format. The FFmpeg renderers are listed after them, so a track goes to
 * FFmpeg only if no device decoder handles it: AC-3, E-AC-3, DTS and TrueHD sound on most
 * phones, 10-bit H.264 and the like.
 */
@OptIn(UnstableApi::class)
private class PlayerRenderers(
    private val app: Context,
    private val ffmpeg: Boolean,
    failedDecoders: Set<String>,
    private val decodesSound: () -> Boolean,
    private val subtitleDelayMs: () -> Int,
    private val soundDelayMs: () -> Int,
) : DefaultRenderersFactory(app) {
    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        // A device decoder that fails to start: try the next one for the same format.
        setEnableDecoderFallback(true)
        // A device decoder that started and then failed on this video ([failedDecoders], filled
        // by the activity) is not offered again: the next one takes over, or FFmpeg.
        setMediaCodecSelector(chipFirst(failedDecoders))
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
        )
        if (ffmpeg) out += FfmpegAudioRenderer(eventHandler, eventListener, audioSink)
    }

    /** As Media3 builds it, but for [SoonHeard], [DecodedSound] and [LateSound]. */
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        LateSound(
            DecodedSound(
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioTrackProvider(SoonHeard)
                    .build(),
                decodesSound,
            ),
            soundDelayMs,
        )

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
        )
        if (ffmpeg) {
            val onTheProcessor = if (Film.isAvailable) {
                SoftVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
            } else {
                FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
            }
            out += OnTheProcessor(context, mediaCodecSelector, onTheProcessor)
        }
    }

    /** Subtitles that are pictures come as they are in the file ([TextSubtitles]): the renderer unpacks them, on a thread of its own. */
    @Suppress("DEPRECATION")
    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
        out += LateText(TextRenderer(output, outputLooper).apply { experimentalSetLegacyDecodingEnabled(true) }, subtitleDelayMs)
    }

    /** The threads that carry a film to the chip and back go before those that load, unpack and check: each picture waits for them. */
    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory = DefaultMediaCodecAdapterFactory(
        app,
        { HandlerThread("StreamDL:decoded", Process.THREAD_PRIORITY_AUDIO) },
        { HandlerThread("StreamDL:decode", Process.THREAD_PRIORITY_AUDIO) },
    )
}

/** Subtitles that are [delayMs] behind what their file says: for them it is that much earlier. */
@OptIn(UnstableApi::class)
internal class LateText(text: Renderer, private val delayMs: () -> Int) : ForwardingRenderer(text) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - delayMs() * 1000L, elapsedRealtimeUs)
}

/**
 * Sound that is heard [delayMs] later than its picture (below 0: earlier). The film goes by the clock of its sound: that clock
 * says so much more than what is heard. It never goes back to before where it began: there the picture waits for its turn.
 */
@OptIn(UnstableApi::class)
internal class LateSound(sink: AudioSink, private val delayMs: () -> Int) : ForwardingAudioSink(sink) {
    private var from = AudioSink.CURRENT_POSITION_NOT_SET

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val heard = super.getCurrentPositionUs(sourceEnded)
        if (heard == AudioSink.CURRENT_POSITION_NOT_SET) return heard
        if (from == AudioSink.CURRENT_POSITION_NOT_SET) from = heard
        val delay = delayMs()
        return if (delay == 0) heard else maxOf(from, heard + delay * 1000L)
    }

    override fun flush() {
        from = AudioSink.CURRENT_POSITION_NOT_SET
        super.flush()
    }

    override fun reset() {
        from = AudioSink.CURRENT_POSITION_NOT_SET
        super.reset()
    }
}

/**
 * Sound that goes out as it is in the file (AC-3, DTS and their like, to a television or an amplifier) is heard as soon as some
 * of it is there. Android waits until the whole buffer of the track is full, and Media3 makes that large enough for the most a
 * format can ever have: 192 KB of E-AC-3, which is 2.4 s of a usual film. The film stands still that long at each start and after
 * each jump, and for ever if the player's own part is full before.
 * (What there must be to start with is the business of [FilmLoadControl]. Before Android 12 the system cannot be told.)
 */
@OptIn(UnstableApi::class)
private object SoonHeard : DefaultAudioSink.AudioTrackProvider {
    private const val BYTES = 4096

    override fun getAudioTrack(
        config: AudioSink.AudioTrackConfig,
        audioAttributes: AudioAttributes,
        audioSessionId: Int,
        context: Context?,
    ): AudioTrack = DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, audioAttributes, audioSessionId, context).also {
        // (A frame of such a format is one byte.)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !Util.isEncodingLinearPcm(config.encoding) && !config.offload && !config.tunneling) {
            // (Without it the sound only begins a little later.)
            runCatching { it.startThresholdInFrames = minOf(BYTES, it.bufferSizeInFrames) }
        }
    }
}

/**
 * As long as [always] says so, no sound goes out as it is in the file: the device or FFmpeg decodes it. Some televisions and
 * amplifiers name formats that they then do not take. (Asked each time the tracks of a video are chosen.)
 */
@OptIn(UnstableApi::class)
internal class DecodedSound(sink: AudioSink, private val always: () -> Boolean) : ForwardingAudioSink(sink) {
    private fun refuses(format: Format) = format.sampleMimeType != MimeTypes.AUDIO_RAW && always()

    override fun supportsFormat(format: Format): Boolean = !refuses(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int = if (refuses(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (refuses(format)) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)
}

/** True if the FFmpeg decoder libraries of this build load on this device. */
private fun ffmpegAvailable(): Boolean =
    try {
        FfmpegLibrary.isAvailable()
    } catch (t: Throwable) {
        // UnsatisfiedLinkError etc.: play with the device's decoders only.
        false
    }

private val warmed = AtomicBoolean()

/**
 * What the first film of a process has to wait for is done before anybody asks for one: the system is asked what its decoders
 * can do, the libraries and the settings are loaded. Once, beside whatever else there is to do.
 */
@OptIn(UnstableApi::class)
internal fun warmPlayer(context: Context) {
    if (warmed.getAndSet(true)) return
    val app = context.applicationContext
    thread(name = "StreamDL:warm") {
        // (Just above the background, which has one slow core to share: a film that is opened meanwhile can have to wait for this.)
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE)
        runCatching {
            SharedPrefsStore(app, "player").getString("")
            listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264).forEach { MediaCodecSelector.DEFAULT.getDecoderInfos(it, false, false) }
            takesBothLayers()
        }
        ffmpegAvailable()
        FilmBytes.isAvailable
    }
}

/**
 * Language codes for the track selector, best first: every language of the device, then
 * English. Media3 compares them with the files' codes in any of their forms ("de", "deu", "ger").
 */
internal fun deviceLanguages(context: Context): List<String> {
    val out = LinkedHashSet<String>()
    val locales = context.resources.configuration.locales
    for (i in 0 until locales.size()) out += locales[i].language.lowercase(Locale.US)
    out += "en"
    return out.filter { code -> code.length in 2..3 && code.all { it in 'a'..'z' } }
}

/**
 * The ExoPlayer for one video.
 *
 * - [headers]: the addon's request headers, already made safe ([sanitizeHeaders]); empty for a
 *   downloaded file. They go out with the http(s) requests of this player, but only to the
 *   server of the stream's own link ([stream]), not to where it redirects or to another server
 *   its playlist names ([addonHeadersGoTo]). The User-Agent among them is no secret and goes
 *   everywhere.
 * - Sound: several audio tracks -> the device's languages first, then English (without this the
 *   track the file marks as default wins, e.g. the dub of a dual-audio release).
 * - Subtitles: [subtitleLanguage] is what the user chose last: null = never chosen (the device's
 *   languages, then English), "" = off (only forced subtitles are shown), else a language code,
 *   tried before the device's languages.
 * - [subtitleLinks]: the addresses of the subtitle files that go with the video ([addonSubtitles]:
 *   an addon's links, files saved with a download), filled in before the video is opened with
 *   them. They are fetched without [headers] and cannot stop the video.
 * - [stream]: the stream being played, null for a downloaded file. An addon's placeholder
 *   clip in its place is not opened: the player fails with a [PlaceholderClipException].
 * - [backBufferMs]: how much of what was played stays in memory (the rule of that name).
 * - Audio focus and "headphones unplugged" are handled by the player itself: it pauses.
 * - [radio]: for sound only. Always the HTTP stack that also takes the "ICY 200 OK" of old radio servers.
 * - [held]: asked by the player's threads; as long as it is true, nothing starts to play (what plays already goes on).
 * - [decodesSound]: asked by the player's threads; as long as it is true, sound is never passed on as it is in the file ([DecodedSound]).
 * - [onRate]: who puts the screen into the rate of the film ([ScreenRate.found]); null: nobody, or Android itself.
 */
@OptIn(UnstableApi::class)
internal fun buildPlayer(
    context: Context,
    headers: List<Pair<String, String>>,
    subtitleLanguage: String?,
    subtitleLinks: Set<String>,
    failedDecoders: Set<String>,
    stream: OpenedStream?,
    backBufferMs: Int,
    radio: Boolean = false,
    held: () -> Boolean = { false },
    decodesSound: () -> Boolean = { false },
    onRate: ((Float) -> Unit)? = null,
    subtitleDelayMs: () -> Int = { 0 },
    soundDelayMs: () -> Int = { 0 },
): ExoPlayer {
    // Media3's own log lines can hold the address being opened (a signed link) or its host, in
    // the text of a network error: none of them are printed. What failed is logged by the
    // activity, as an error code only.
    androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)

    val closed = stream != null && HomeNetwork.closed(stream.uri.toString())
    val http = streamHttp(headers, stream, radio, if (closed) HomeNetwork.CLOSED_WAIT_MS.toInt() else CONNECT_TIMEOUT_MS)
    val memory = FilmMemory.of(context)
    val film = if (closed || radio) null else stream?.let { filmReader(context, headers, it) }
    // DefaultDataSource: http(s) through the factory above, file paths and content: directly.
    val media = DefaultDataSource.Factory(context, http)
    val plain = DefaultDataSource.Factory(context, httpFactory(SUBTITLE_TIMEOUT_MS).setConnectTimeoutMs(SUBTITLE_TIMEOUT_MS))
    val silent = ConcurrentHashMap.newKeySet<String>()
    val bufferBytes = playerBufferBytes(Runtime.getRuntime().maxMemory(), memory.totalMem)
    val little = bufferBytes < LITTLE_BUFFER
    val mediaSources = DefaultMediaSourceFactory(
        DataSource.Factory {
            val video = media.createDataSource().let { if (stream != null && film != null) FilmDataSource(stream.uri, film, it) else it }
            SubtitleAwareDataSource(if (stream == null || film != null) ReadAhead(video) else video, plain.createDataSource(), subtitleLinks, silent, stream)
        },
        FilmExtractors(oneLayer = !takesBothLayers(), onRate),
    )
        .setSubtitleParserFactory(TextSubtitles())
        // The other languages of a film take a part of the buffer. Where that is large it is worth it: a change of the language needs no new request.
        // (Nor does it where the core has the reserve: that has all of them.)
        .setLoadOnlySelectedTracks(little || film != null)
        .setLoadErrorHandlingPolicy(SomeAreFinal(closed))

    val languages = deviceLanguages(context).toTypedArray()
    val selector = DefaultTrackSelector(context)
    val parameters = selector.buildUponParameters().setPreferredAudioLanguages(*languages)
    when (subtitleLanguage) {
        // Exactly what "None" in the controller's subtitle menu sets.
        "" -> parameters.setPreferredTextLanguages().setIgnoredTextSelectionFlags(C.SELECTION_FLAG_FORCED.inv())
        null -> parameters.setPreferredTextLanguages(*languages)
        else -> parameters.setPreferredTextLanguages(subtitleLanguage, *languages)
    }
    selector.setParameters(parameters)

    val ffmpeg = ffmpegAvailable()
    if (!ffmpeg) Log.w(TAG, "player: the FFmpeg decoders are not available, using the device's decoders only")

    return ExoPlayer.Builder(context, PlayerRenderers(context, ffmpeg, failedDecoders, decodesSound, subtitleDelayMs, soundDelayMs))
        .setMediaSourceFactory(if (radio) mediaSources else FilmSources(mediaSources, held))
        .setTrackSelector(selector)
        .setLoadControl(FilmLoadControl(bufferBytes, if (little) 0 else backBufferMs, film, film?.let { FilmMemory(context, it) }, held = held))
        // (One of the two asks for the rate of the screen.)
        .setVideoChangeFrameRateStrategy(if (onRate != null) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        // A jump may end at a key frame close by: the picture is there without decoding all the way to the exact place.
        .setSeekParameters(SeekParameters(SEEK_TOLERANCE_US, SEEK_TOLERANCE_US))
        .setSeekBackIncrementMs(SEEK_STEP_MS)
        .setSeekForwardIncrementMs(SEEK_STEP_MS)
        .build()
}

/** The message for a video of 8K where nothing can decode it. */
internal fun tooLargeMessage(onTv: Boolean): String = "This video is larger than 4K, and this ${if (onTv) "TV" else "device"} cannot play it. Choose another version."

/**
 * The message for a stream that failed with [code] (a [PlaybackException] error code).
 * [started]: it had been playing. A downloaded file and "no connection" have their own texts
 * (see `PlayerActivity.fail`).
 */
internal fun streamErrorMessage(code: Int, started: Boolean): String = when (code) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_TIMEOUT,
    ->
        if (started) {
            "Playback stopped: the server no longer answers."
        } else {
            "The server of this stream did not answer."
        }
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    ->
        if (started) {
            "Playback stopped: the link no longer works."
        } else {
            "The link of this stream does not work."
        }
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
        "Android does not allow the http:// link of this stream."
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    -> "This stream is not a video the player can read."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    ->
        if (started) {
            "Playback stopped: the video is damaged here."
        } else {
            "This stream could not be played."
        }
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    -> "This device cannot play this format."
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    -> "This device cannot play the sound of this video."
    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
    -> "This stream is copy-protected."
    else ->
        if (started) {
            "Playback stopped."
        } else {
            "This video could not be played."
        }
}

/**
 * How [stream] is asked for. One with request [headers] gets the HTTP stack that decides at every
 * redirect whether they go along ([AddonHeaders]), and so does [radio]; every other stream the
 * usual one.
 */
@OptIn(UnstableApi::class)
private fun streamHttp(headers: List<Pair<String, String>>, stream: OpenedStream?, radio: Boolean, connectTimeoutMs: Int = CONNECT_TIMEOUT_MS): DataSource.Factory {
    var userAgent: String? = null
    val properties = LinkedHashMap<String, String>()
    for ((name, value) in headers) {
        if (name.equals("User-Agent", ignoreCase = true)) userAgent = value else properties[name] = value
    }
    return when {
        stream != null && isTorrentAddress(stream.uri.toString()) -> httpFactory(TORRENT_TIMEOUT_MS)
        properties.isEmpty() && !radio -> DirectFactory(httpFactory().setUserAgent(userAgent).setConnectTimeoutMs(connectTimeoutMs))
        else -> DirectFactory(headersHttpFactory(properties, userAgent, stream?.uri, connectTimeoutMs))
    }
}

/**
 * [stream] read by the core, which is asked for it now: the answer is there sooner than the player. null: not a film on a web
 * server, or the system has a proxy, which the core does not know.
 */
private fun filmReader(context: Context, headers: List<Pair<String, String>>, stream: OpenedStream): FilmReader? {
    val link = (if (stream.isFilm) filmLink(stream.uri.toString(), headers) else null) ?: return null
    val reader = WarmFilms.take(context, link) ?: newReader(context, link)
    thread(name = "StreamDL:film") { reader.ask() }
    return reader
}

/** What the core asks a server for: the address, and all the headers. */
internal data class FilmLink(val url: String, val headers: List<Pair<String, String>>) {
    /** Both can hold a signature or credentials: never print them. */
    override fun toString() = "FilmLink"
}

/** [url], if the core can read a film from there; [headers]: already made safe. */
internal fun filmLink(url: String, headers: List<Pair<String, String>>): FilmLink? {
    val uri = Uri.parse(url)
    val scheme = uri.scheme?.lowercase(Locale.US)
    val ours = (scheme == "http" || scheme == "https") && !isTorrentAddress(url) &&
        !isManifest(uri.path.orEmpty(), null) && System.getProperty("$scheme.proxyHost").isNullOrEmpty()
    if (!ours || !FilmBytes.isAvailable) return null
    val named = headers.any { it.first.equals("User-Agent", ignoreCase = true) }
    return FilmLink(url, if (named) headers else headers + ("User-Agent" to System.getProperty("http.agent").orEmpty()))
}

internal fun newReader(context: Context, link: FilmLink): FilmReader {
    val app = context.applicationContext
    return FilmReader(link.url, link.headers, isMemoryLow = { FilmMemory.of(app).lowMemory }, log = { Log.i(TAG, "player: $it") }) {
        FilmMemory.of(app).let { filmRoomBytes(it.totalMem, it.availMem - it.threshold, Process.is64Bit()) }
    }
}

/** What to open in the place of an address that turned out to be a playlist ([lookInside]). */
internal class Reopening(val uri: Uri, val mimeType: String?)

/**
 * The player could not make anything of [uri]: a playlist behind a redirect or with a wrong
 * content type looks like a broken video to it. Reads the beginning of what the address sends
 * ([openedAs]) and says how to open it; null: it is no playlist.
 */
@OptIn(UnstableApi::class)
internal suspend fun lookInside(uri: Uri, headers: List<Pair<String, String>>, stream: OpenedStream, radio: Boolean = false): Reopening? = withContext(Dispatchers.IO) {
    val source = streamHttp(headers, stream, radio).createDataSource()
    val text = try {
        source.open(DataSpec(uri))
        val buffer = ByteArray(PLAYLIST_TEXT_BYTES)
        var size = 0
        while (size < buffer.size) {
            val n = source.read(buffer, size, buffer.size - size)
            if (n == C.RESULT_END_OF_INPUT) break
            size += n
            // Sound or video: seen in the first bytes, no need to read on.
            if ((0 until minOf(size, 64)).any { buffer[it] in 0..8 }) break
        }
        String(buffer, 0, size, Charsets.UTF_8)
    } catch (e: IOException) {
        return@withContext null
    } finally {
        runCatching { source.close() }
    }
    when (val found = openedAs(text)) {
        OpenedAs.Hls -> Reopening(uri, MimeTypes.APPLICATION_M3U8)
        OpenedAs.Dash -> Reopening(uri, MimeTypes.APPLICATION_MPD)
        is OpenedAs.Link -> Reopening(Uri.parse(found.url), null)
        null -> null
    }
}

private fun httpFactory(readTimeoutMs: Int = HTTP_TIMEOUT_MS): DefaultHttpDataSource.Factory =
    DefaultHttpDataSource.Factory()
        // CDN links answer with redirects, also from https to http and back.
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
        .setReadTimeoutMs(readTimeoutMs)

/** Redirects followed for one request (as many as Media3's own HTTP stack follows). */
private const val MAX_REDIRECTS = 20

/** One connection pool for all players. It follows no redirect itself: [AddonHeaders] does. */
private val headersHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(HTTP_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()
}

/**
 * The HTTP stack of a stream that came with request [headers] (not the User-Agent, which is
 * [userAgent]). Without one of its own the requests name the system's, as [httpFactory] does.
 * [stream]: the link of the stream, whose server is the one that gets the headers.
 */
@OptIn(UnstableApi::class)
private fun headersHttpFactory(headers: Map<String, String>, userAgent: String?, stream: Uri?, connectTimeoutMs: Int): HttpDataSource.Factory =
    OkHttpDataSource.Factory(
        headersHttpClient.newBuilder().connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS).addInterceptor(AddonHeaders(headers, stream?.toString()?.toHttpUrlOrNull())).build(),
    )
        .setUserAgent(userAgent ?: System.getProperty("http.agent"))

/**
 * Adds the addon's request headers to the player's requests and follows their redirects, also
 * from https to http and back (CDN links do that). The headers can hold the addon's
 * credentials (Authorization, Cookie, a token), so they go only where [addonHeadersGoTo] says:
 * to the server of the stream's own link ([origin]). Not to another host or from https to http,
 * whether a redirect leads there or the playlist of an HLS or DASH stream names it. Media3's own
 * HTTP stack sends its request properties with every request and again at every redirect.
 * With no [origin] (a link that is no http address) they go nowhere.
 *
 * A header the player sets itself (Range, Accept-Encoding) is not replaced.
 */
private class AddonHeaders(private val headers: Map<String, String>, private val origin: HttpUrl?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val first = chain.request()
        var request = requestTo(first, first.url)
        var redirects = 0
        while (true) {
            val response = chain.proceed(request)
            val followed = first.method == "GET" || first.method == "HEAD"
            val next = if (followed && response.isRedirect) response.header("Location")?.let { response.request.url.resolve(it) } else null
            // No (usable) address to go on to, or too many: the player gets this answer.
            if (next == null || redirects++ >= MAX_REDIRECTS) return response
            response.close()
            request = requestTo(first, next)
        }
    }

    private fun requestTo(first: Request, url: HttpUrl): Request {
        val from = origin
        if (from == null || !addonHeadersGoTo(from.scheme, from.host, from.port, url.scheme, url.host, url.port)) {
            return first.newBuilder().url(url).build()
        }
        val all = first.headers.newBuilder()
        for ((name, value) in headers) {
            // Values are free of control characters ([sanitizeHeaders]) but need not be ASCII.
            if (first.header(name) == null) all.addUnsafeNonAscii(name, value)
        }
        return first.newBuilder().url(url).headers(all.build()).build()
    }
}

/** The stream a player was built for: its link, the size its addon named for it, if any, and whether it is a film, not a broadcast. */
internal class OpenedStream(val uri: Uri, val expectedBytes: Long?, val isFilm: Boolean = false)

/**
 * The link led to an addon's placeholder clip ("your file is being downloaded"), not to
 * the video ([isPlaceholderClip]). Thrown when the link is opened; nothing of the clip is read.
 */
internal class PlaceholderClipException : IOException("a placeholder clip, not the video")

/** True if this playback error is a [PlaceholderClipException]. */
internal fun Throwable.isPlaceholderClip(): Boolean {
    var cause: Throwable? = this
    var depth = 0
    while (cause != null && depth++ < 8) {
        if (cause is PlaceholderClipException) return true
        cause = cause.cause
    }
    return false
}

/**
 * A placeholder clip stays one however often the link is asked, and a server at home that Android
 * keeps the app from ([closed]) does not answer the next time either: the player does not try again.
 * A server that does not answer at all when the video is opened is asked once more, not three times,
 * and not again when it took the connection and was waited for as long as it goes.
 */
@OptIn(UnstableApi::class)
private class SomeAreFinal(private val closed: Boolean) : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        val shut = closed && (error as? HttpDataSource.HttpDataSourceException)?.type == HttpDataSource.HttpDataSourceException.TYPE_OPEN
        val waited = loadErrorInfo.errorCount > 1 || loadErrorInfo.loadEventInfo.loadDurationMs > 2 * CONNECT_TIMEOUT_MS
        val silent = waited && loadErrorInfo.loadEventInfo.dataSpec.position == 0L && error.isSilence()
        return if (shut || silent || error.isPlaceholderClip()) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
    }
}

/** No connection, or no answer: nothing the server said. */
@OptIn(UnstableApi::class)
private fun IOException.isSilence(): Boolean = this is HttpDataSource.HttpDataSourceException && type == HttpDataSource.HttpDataSourceException.TYPE_OPEN &&
    this !is HttpDataSource.InvalidResponseCodeException && this !is HttpDataSource.InvalidContentTypeException

/**
 * The data source of everything the player reads. It stops a placeholder clip that is sent in
 * the place of the video ([PlaceholderClipException]), and it opens the subtitle files that go
 * with it ([subtitleLinks]) apart from everything else:
 * - through [plain], so the stream's request headers (which can hold its credentials) never go
 *   to a subtitle server;
 * - a subtitle file that cannot be fetched reads as an empty file. Without this a dead subtitle
 *   link would end the playback of a video that is fine. One whose server does not answer in time
 *   is not asked again ([silent]): the video would wait for it after every jump.
 */
@OptIn(UnstableApi::class)
private class SubtitleAwareDataSource(
    private val media: DataSource,
    private val plain: DataSource,
    private val subtitleLinks: Set<String>,
    private val silent: MutableSet<String>,
    private val stream: OpenedStream?,
) : DataSource {
    private var open: DataSource? = null
    private var subtitle = false
    private var uri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        media.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        subtitle = dataSpec.uri.toString() in subtitleLinks
        if (!subtitle) {
            open = media
            val length = media.open(dataSpec)
            if (stream != null && isPlaceholder(stream, dataSpec, length)) {
                // Decided here, before a byte of it is read: nothing of the clip is shown or played.
                runCatching { media.close() }
                open = null
                throw PlaceholderClipException()
            }
            return length
        }
        if (dataSpec.uri.toString() in silent) return 0L
        return try {
            open = plain
            plain.open(dataSpec)
        } catch (e: IOException) {
            if ((e as? DataSourceException)?.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) silent += dataSpec.uri.toString()
            runCatching { plain.close() }
            open = null
            0L
        }
    }

    /**
     * [media] has just answered [dataSpec] with [length] bytes: is that a placeholder clip in the
     * place of [stream]? Asked only where the length is the size of the whole video
     * ([mayBePlaceholderClip]): not for the playlist or a segment of an HLS or DASH stream, and
     * not for a part of the file.
     */
    private fun isPlaceholder(stream: OpenedStream, dataSpec: DataSpec, length: Long): Boolean {
        // After the redirects: the file's own address.
        val resolved = media.uri
        val contentType = media.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value?.firstOrNull()
        val progressive = !isManifest(dataSpec.uri.path.orEmpty(), contentType) && !isManifest(resolved?.path.orEmpty(), null)
        val whole = mayBePlaceholderClip(
            mainUri = dataSpec.uri == stream.uri,
            position = dataSpec.position,
            unbounded = dataSpec.length == C.LENGTH_UNSET.toLong(),
            progressive = progressive,
        )
        return whole && isPlaceholderClip(resolved?.lastPathSegment.orEmpty(), length, stream.expectedBytes)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = open ?: return C.RESULT_END_OF_INPUT
        if (!subtitle) return source.read(buffer, offset, length)
        return try {
            source.read(buffer, offset, length)
        } catch (e: IOException) {
            // The rest of the subtitle file is lost; what was read is shown.
            C.RESULT_END_OF_INPUT
        }
    }

    override fun getUri(): Uri? = open?.uri ?: uri

    override fun getResponseHeaders(): Map<String, List<String>> = open?.responseHeaders ?: emptyMap()

    override fun close() {
        val source = open
        open = null
        uri = null
        source?.close()
    }
}

/** At most this many of the addons' subtitle files are offered of one language, and in all. (Each is loaded only when it is shown.) */
private const val MAX_SUBTITLES_PER_LANGUAGE = 2
private const val MAX_ADDON_SUBTITLES = 60

/**
 * Subtitle files as extra subtitle tracks of the video: those saved with a download ([saved];
 * their `url` is a path on the device), those that came with its stream ([ofStream]: made for this
 * file, so all of them, and first) and those the subtitle addons have for it ([tracks]).
 *
 * Addons return long lists (every language, several files each). So: the languages in
 * [preferred] come first, then the others in the addon's order; a few files per language ([mostOfOwn]
 * in one of [preferred]), the saved ones first. Each is labelled with its addon's name (and the addon's own label for the
 * file, if any), and has an id that starts with "addon:": the player's subtitle menu names it
 * by language and addon from that ([subtitleMenu]). They are also marked "supplementary".
 * The file type is taken from the link (WebVTT, SSA/ASS, TTML), else SubRip, what addons serve.
 */
@OptIn(UnstableApi::class)
internal fun addonSubtitles(
    tracks: List<SubtitleTrack>,
    preferred: List<String>,
    saved: List<SubtitleTrack> = emptyList(),
    ofStream: List<SubtitleTrack> = emptyList(),
    mostOfOwn: Int = MAX_SUBTITLES_PER_LANGUAGE,
): List<MediaItem.SubtitleConfiguration> {
    data class Kept(val language: String, val track: SubtitleTrack, val uri: Uri)

    fun languageOf(track: SubtitleTrack) = Util.normalizeLanguageCode(addonLanguage(track.lang)).ifBlank { C.LANGUAGE_UNDETERMINED }

    val wanted = preferred.map { Util.normalizeLanguageCode(it) }
    val perLanguage = HashMap<String, Int>()
    val kept = ArrayList<Kept>()
    for (track in saved) {
        val language = languageOf(track)
        perLanguage[language] = (perLanguage[language] ?: 0) + 1
        kept += Kept(language, track, Uri.fromFile(File(track.url)))
    }
    val seen = HashSet<String>()
    for ((at, track) in (ofStream + tracks).withIndex()) {
        // Only links: an addon cannot name a file on the device.
        val uri = Uri.parse(track.url)
        val scheme = uri.scheme?.lowercase(Locale.US)
        if ((scheme != "http" && scheme != "https") || !seen.add(track.url)) continue
        val language = languageOf(track)
        if (at >= ofStream.size) {
            val count = perLanguage[language] ?: 0
            if (count >= if (language in wanted) mostOfOwn else MAX_SUBTITLES_PER_LANGUAGE) continue
            perLanguage[language] = count + 1
        }
        kept += Kept(language, track, uri)
    }
    val ordered = kept.sortedBy { wanted.indexOf(it.language).let { at -> if (at < 0) Int.MAX_VALUE else at } }
    return ordered.take(MAX_ADDON_SUBTITLES).map { (language, track, uri) ->
        MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(subtitleMimeType(track.url))
            .setLanguage(language)
            .setLabel(
                listOfNotNull(ownLabel(track), track.addonName.ifBlank { null })
                    .joinToString(LABEL_AND_ADDON)
                    .ifEmpty { "Subtitle addon" },
            )
            .setRoleFlags(C.ROLE_FLAG_SUPPLEMENTARY)
            .setId("addon:${track.id}")
            .build()
    }
}

internal const val LABEL_AND_ADDON = " · "

/** What tells the file from the others in its language: the addon's label, or more than a name in the language ("English (SDH)"). */
private fun ownLabel(track: SubtitleTrack): String? =
    track.label?.trim()?.takeIf { it.isNotEmpty() && it != track.addonName } ?: track.lang.trim().takeIf { ' ' in it }

/**
 * A subtitle addon's language as a code the player knows. OpenSubtitles has codes of its own for
 * some languages; left as they are, the menu would show them as words ("Pob").
 */
private fun addonLanguage(lang: String): String = when (val code = lang.trim().lowercase(Locale.US)) {
    "pob", "pb" -> "pt-br"
    "zht" -> "zh-tw"
    "zhe" -> "zh"
    "ze" -> "zh"
    // (Media3 knows the codes, but not the names some addons send.)
    else -> languageOfName(code)?.let { if (it == "pt" && "brazil" in code) "pt-br" else it } ?: code
}

/** A type named after the "?" ("?url=https%3A%2F%2Fa.example%2F1.vtt", "&format=vtt"). */
private val VTT_IN_QUERY = Regex("[.=](?:web)?vtt\\b", RegexOption.IGNORE_CASE)
private val ASS_IN_QUERY = Regex("[.=](?:ass|ssa)\\b", RegexOption.IGNORE_CASE)

internal fun subtitleMimeType(url: String): String {
    val uri = Uri.parse(url)
    val path = uri.path.orEmpty().lowercase(Locale.US)
    val query = uri.encodedQuery.orEmpty()
    return when {
        path.endsWith(".vtt") || path.endsWith(".webvtt") -> MimeTypes.TEXT_VTT
        path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
        path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
        path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
        VTT_IN_QUERY.containsMatchIn(query) -> MimeTypes.TEXT_VTT
        ASS_IN_QUERY.containsMatchIn(query) -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

/** "SRT": what a menu calls the type of a subtitle track. */
internal fun subtitleFormat(type: String?): String? = when (type) {
    MimeTypes.APPLICATION_SUBRIP -> "SRT"
    MimeTypes.TEXT_SSA -> "ASS"
    MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_MP4VTT -> "VTT"
    MimeTypes.APPLICATION_TTML -> "TTML"
    MimeTypes.APPLICATION_TX3G -> "TX3G"
    MimeTypes.APPLICATION_PGS -> "PGS"
    MimeTypes.APPLICATION_VOBSUB -> "VOB"
    MimeTypes.APPLICATION_DVBSUBS -> "DVB"
    MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708, MimeTypes.APPLICATION_MP4CEA608 -> "CC"
    else -> null
}

/** The same for a sound track: "E-AC3". */
internal fun soundFormat(type: String?): String? = when (type) {
    MimeTypes.AUDIO_AAC -> "AAC"
    MimeTypes.AUDIO_AC3 -> "AC3"
    MimeTypes.AUDIO_E_AC3 -> "E-AC3"
    MimeTypes.AUDIO_E_AC3_JOC -> "Atmos"
    MimeTypes.AUDIO_AC4 -> "AC4"
    MimeTypes.AUDIO_TRUEHD -> "TrueHD"
    MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
    MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
    MimeTypes.AUDIO_DTS_X -> "DTS:X"
    MimeTypes.AUDIO_MPEG -> "MP3"
    MimeTypes.AUDIO_MPEG_L2 -> "MP2"
    MimeTypes.AUDIO_OPUS -> "Opus"
    MimeTypes.AUDIO_VORBIS -> "Vorbis"
    MimeTypes.AUDIO_FLAC -> "FLAC"
    MimeTypes.AUDIO_ALAC -> "ALAC"
    MimeTypes.AUDIO_RAW -> "PCM"
    else -> null
}
