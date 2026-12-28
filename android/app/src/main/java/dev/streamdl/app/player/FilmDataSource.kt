package dev.streamdl.app.player

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.io.IOException

/**
 * The film at [uri] from the core ([FilmReader]); everything else, and a film the core does not read (its server is an unusual
 * one, or does not answer it), through [usual].
 */
@OptIn(UnstableApi::class)
internal class FilmDataSource(private val uri: Uri, private val reader: FilmReader, private val usual: DataSource) : BaseDataSource(/* isNetwork = */ true) {
    private var film = 0L
    private var spec: DataSpec? = null
    private var at = 0L
    private var left = 0L

    /** The film is open here; if not, it is in [usual]. */
    private var here = false

    init {
        // Who listens hears of both. (A playlist can hide behind the link of a film: its quality goes by how fast it comes.)
        usual.addTransferListener(object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = transferInitializing(dataSpec)
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = transferStarted(dataSpec)
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = this@FilmDataSource.bytesTransferred(bytesTransferred)
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = transferEnded()
        })
    }

    override fun open(dataSpec: DataSpec): Long {
        film = if (dataSpec.uri == uri) told(dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN) { reader.open() } else 0
        if (film == 0L) return usual.open(dataSpec)
        transferInitializing(dataSpec)
        val length = reader.length(film)
        if (dataSpec.position > length) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        spec = dataSpec
        at = dataSpec.position
        left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) length - at else minOf(dataSpec.length, length - at)
        here = true
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val spec = spec ?: return usual.read(buffer, offset, length)
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = told(spec, HttpDataSource.HttpDataSourceException.TYPE_READ) { reader.read(film, at, buffer, offset, minOf(length.toLong(), left).toInt()) }
        if (n == FilmCore.END) return C.RESULT_END_OF_INPUT
        at += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = if (here) Uri.parse(reader.about(film).first) else usual.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (here) mapOf("Content-Type" to listOf(reader.about(film).second)).filterValues { it.first().isNotEmpty() } else usual.responseHeaders

    override fun close() {
        spec = null
        if (!here) return usual.close()
        here = false
        transferEnded()
    }

    /** What goes wrong in the words of Media3's own HTTP stack: what is tried again and what is said about it goes by them. */
    private fun <T> told(spec: DataSpec, type: Int, work: () -> T): T =
        try {
            work()
        } catch (e: FilmRefusedException) {
            throw HttpDataSource.InvalidResponseCodeException(e.status, null, e, emptyMap(), spec, ByteArray(0))
        } catch (e: FilmLostException) {
            val code = if (e.silent) PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT else PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            throw HttpDataSource.HttpDataSourceException(e as IOException, spec, code, type)
        }
}

/** The film gives memory back when the system asks for it. */
internal class FilmMemory(context: Context, private val reader: FilmReader) : ComponentCallbacks2 {
    private val app = context.applicationContext

    init {
        app.registerComponentCallbacks(this)
    }

    fun close() = app.unregisterComponentCallbacks(this)

    @Suppress("DEPRECATION") // (Before Android 14 the system says it while the app is seen, too.)
    override fun onTrimMemory(level: Int) = when {
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> reader.hide()
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> reader.shrink()
        else -> Unit
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = reader.shrink()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    companion object {
        fun of(context: Context): ActivityManager.MemoryInfo =
            ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    }
}

/**
 * How much Media3 loads ahead: [bytes] on the Java heap, or [FILM_PLAYER_BYTES] of them (and what was played, [backBufferMs]) where
 * the core has the reserve ([film]).
 * When the player stops, that is given back. While it is [held] nothing starts to play.
 */
@OptIn(UnstableApi::class)
internal class FilmLoadControl(
    private val bytes: Int,
    backBufferMs: Int,
    private val film: FilmReader?,
    private val memory: FilmMemory?,
    private val pool: DefaultAllocator = DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    private val held: () -> Boolean = { false },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : DefaultLoadControl(
    pool,
    // (The second of each pair is for a file on this device: Media3 would read on only when a second is left.)
    BUFFER_MS, BUFFER_MS, BUFFER_MS, BUFFER_MS, START_MS, START_MS, START_AGAIN_MS, START_AGAIN_MS,
    if (film == null) bytes else C.LENGTH_UNSET, /* prioritizeTimeOverSizeThresholds = */ false, false,
    // From the key frame before it: the picture of a jump back is there without a request.
    backBufferMs, /* retainBackBufferFromKeyframe = */ backBufferMs > 0,
) {
    private val period = Timeline.Period()
    private val little = minOf(bytes.toLong(), FILM_PLAYER_BYTES + if (backBufferMs > 0) BACK_BUFFER_MAX_BYTES else 0).toInt()

    override fun calculateTargetBufferBytes(parameters: LoadControl.Parameters, trackSelectionArray: Array<out ExoTrackSelection?>): Int =
        if (film?.isRead == true) little else bytes

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val goesOn = super.shouldContinueLoading(parameters)
        if (film == null) return goesOn
        if (film.isRead && parameters.playWhenReady) film.plays(parameters.timeline.getPeriodByUid(parameters.mediaPeriodId.periodUid, period).durationUs.coerceAtLeast(0) / 1e6)
        // (Picture and sound can lie so far apart in the file that both do not fit. And once nothing loads, it plays with whatever is there.)
        val needed = if (parameters.rebuffering) START_AGAIN_MS else START_MS
        return goesOn || (stands(parameters) || parameters.bufferedDurationUs < needed * 1000L) && pool.totalBytesAllocated < bytes
    }

    private var place = C.TIME_UNSET
    private var placeSince = 0L

    /** It should play and does not move: the sound can want more of the film than the small part holds before it starts. */
    private fun stands(parameters: LoadControl.Parameters): Boolean {
        val now = clock()
        if (parameters.playbackPositionUs != place || !parameters.playWhenReady || held()) {
            place = parameters.playbackPositionUs
            placeSince = now
        }
        return now - placeSince >= STANDS_MS
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (held()) return false
        if (!super.shouldStartPlayback(parameters)) return startsSooner(parameters)
        // After it ran out: Media3's own part may be full before there is enough of a large film.
        val missing = START_AGAIN_MS / 1e3 - parameters.bufferedDurationUs / 1e6
        return !parameters.rebuffering || missing <= 0 || film?.isRead != true || film.holds(missing)
    }

    /** A film that comes much faster than it plays needs hardly any reserve to start with. After it ran out it is not trusted any more. */
    private fun startsSooner(parameters: LoadControl.Parameters): Boolean {
        val speed = parameters.playbackSpeed.toDouble()
        return film?.isRead == true && !parameters.rebuffering && parameters.bufferedDurationUs >= START_FAST_MS * 1000L * speed &&
            film.pace() >= FAST * maxOf(speed, 1.0)
    }

    override fun onStopped(playerId: PlayerId) {
        super.onStopped(playerId)
        film?.close()
    }

    override fun onReleased(playerId: PlayerId) {
        super.onReleased(playerId)
        film?.close(forGood = true)
        memory?.close()
    }

    private companion object {
        /** How much of a video is loaded ahead, if the buffer holds that much. */
        const val BUFFER_MS = 50_000

        /** How much there must be to start, and to go on after it ran out: more, or a line that is just too slow stops it every few seconds. */
        const val START_MS = 1_000
        const val START_AGAIN_MS = 4_000

        const val STANDS_MS = 700L

        /** To start with if it was seen to come so many times faster than it plays. */
        const val START_FAST_MS = 300
        const val FAST = 2.0
    }
}
