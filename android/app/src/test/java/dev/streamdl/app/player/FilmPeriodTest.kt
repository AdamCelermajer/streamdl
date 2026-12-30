package dev.streamdl.app.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultCompositeSequenceableLoaderFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

private const val SEC = 1_000_000L

/**
 * One file as Media3's ProgressiveMediaPeriod loads it: a piece at a time, and each needs a yes. [pieceUs]: how much is played
 * in one. While [silent] its server sends nothing. It has a key frame each [keysUs]. [opensLate]: a subtitle file, which Media3
 * asks for only when it is chosen, from the place it was prepared for.
 */
private class Part(
    mimeType: String, private val lengthUs: Long, private val pieceUs: Long, private val keysUs: Long = 10 * SEC, private val opensLate: Boolean = false,
) : MediaPeriod {
    private val group = TrackGroup(Format.Builder().setSampleMimeType(mimeType).build())
    private var callback: MediaPeriod.Callback? = null
    private var gate = false
    private var seen = false
    var enabled = false
    var loadedUs = 0L
    var pieces = 0
    var silent = false
    val done get() = loadedUs >= lengthUs

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        if (opensLate) loadedUs = positionUs else gate = true
        callback.onPrepared(this)
    }

    /** The server sends the next piece, if it may. */
    fun comes() {
        if (!gate || silent || !enabled || done) return
        loadedUs = minOf(loadedUs + pieceUs, lengthUs)
        pieces++
        gate = false
        callback?.onContinueLoadingRequested(this)
    }

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = (enabled && !done && !gate).also { if (it) gate = true }
    override fun getBufferedPositionUs() = if (done || !enabled) C.TIME_END_OF_SOURCE else loadedUs
    override fun getNextLoadPositionUs() = bufferedPositionUs
    override fun isLoading() = gate && enabled && !done

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray, streams: Array<SampleStream?>, streamResetFlags: BooleanArray, positionUs: Long,
    ): Long {
        var newly = false
        for (i in selections.indices) {
            if (selections[i] == null || !mayRetainStreamFlags[i]) streams[i] = null
            if (selections[i] == null || streams[i] != null) continue
            streams[i] = Nothing
            streamResetFlags[i] = true
            newly = true
        }
        val was = enabled
        enabled = streams.any { it != null }
        // (The first time it is told of its place only if that is not the beginning.)
        if (newly && (if (seen) !was || positionUs > loadedUs else positionUs != 0L)) seekToUs(positionUs)
        seen = true
        return positionUs
    }

    override fun seekToUs(positionUs: Long): Long {
        loadedUs = positionUs
        gate = false
        return positionUs
    }

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        (positionUs / keysUs * keysUs).let { seekParameters.resolveSeekPositionUs(positionUs, it, it + keysUs) }
    override fun getTrackGroups() = TrackGroupArray(group)
    override fun maybeThrowPrepareError() = Unit
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = Unit
    override fun readDiscontinuity() = C.TIME_UNSET
    override fun reevaluateBuffer(positionUs: Long) = Unit

    private object Nothing : SampleStream {
        override fun isReady() = false
        override fun maybeThrowError() = Unit
        override fun readData(formatHolder: androidx.media3.exoplayer.FormatHolder, buffer: androidx.media3.decoder.DecoderInputBuffer, readFlags: Int) = C.RESULT_NOTHING_READ
        override fun skipData(positionUs: Long) = 0
    }
}

class FilmPeriodTest {
    private val film = Part(MimeTypes.VIDEO_H264, 6_000 * SEC, 2 * SEC)

    /** What the player does with [parts]: it asks for more while less than 50 s of the film lie ahead of [atUs]. */
    private inner class Player(vararg parts: Part, wrapped: Boolean = true, fromUs: Long = 0, backUs: Long = 0) : MediaPeriod.Callback {
        private val all = parts.toList()
        val period = merged(*parts).let { if (wrapped) FilmPeriod(it, backUs) else it }
        private val streams = arrayOfNulls<SampleStream>(parts.size)
        private var prepared = false
        var atUs = fromUs

        init {
            period.prepare(this, fromUs)
            assertTrue(prepared)
        }

        override fun onPrepared(mediaPeriod: MediaPeriod) {
            assertTrue(mediaPeriod === period)
            prepared = true
        }

        override fun onContinueLoadingRequested(source: MediaPeriod) {
            assertTrue(source === period)
            loads()
        }

        fun choose(vararg on: Boolean): Long {
            val groups = period.trackGroups
            val chosen = Array(on.size) { if (on[it]) selection(groups.get(it)) else null }
            return period.selectTracks(chosen, BooleanArray(on.size) { true }, streams, BooleanArray(on.size), atUs).also { atUs = it }
        }

        fun jump(toUs: Long) {
            atUs = period.seekToUs(toUs)
        }

        fun loads() {
            val next = period.nextLoadPositionUs
            if (next != C.TIME_END_OF_SOURCE && next - atUs < 50 * SEC) period.continueLoading(LoadingInfo.Builder().setPlaybackPositionUs(atUs).build())
        }

        fun goesOn(times: Int = 200) = repeat(times) {
            loads()
            all.forEach { it.comes() }
        }

        val aheadUs get() = period.bufferedPositionUs - atUs
    }

    private fun merged(vararg parts: Part): MediaPeriod =
        Class.forName("androidx.media3.exoplayer.source.MergingMediaPeriod").constructors.single().apply { isAccessible = true }
            .newInstance(DefaultCompositeSequenceableLoaderFactory(), LongArray(parts.size), parts) as MediaPeriod

    private fun selection(group: TrackGroup) = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoTrackSelection::class.java)) { self, method, args ->
        when (method.name) {
            "getTrackGroup" -> group
            "length" -> group.length
            "getFormat", "getSelectedFormat" -> group.getFormat(0)
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            else -> error(method.name)
        }
    } as ExoTrackSelection

    private fun subtitle(silent: Boolean = false, pieceUs: Long = 10_000 * SEC) = Part(MimeTypes.APPLICATION_SUBRIP, 6_000 * SEC, pieceUs, opensLate = true).also { it.silent = silent }

    @Test
    fun `without this a subtitle that does not come stops the film`() {
        val player = Player(film, subtitle(silent = true), wrapped = false)
        player.choose(true, true)
        player.goesOn()
        // (If this fails, Media3 does it better by now, and much of FilmPeriod can go.)
        assertTrue("${film.pieces}", film.pieces <= 1)
    }

    @Test
    fun `a subtitle that comes late does not hold up the film`() {
        val late = subtitle(silent = true)
        val player = Player(film, late)
        player.choose(true, true)
        player.goesOn()
        assertEquals(50 * SEC, player.aheadUs)
        assertEquals(player.period.bufferedPositionUs, player.period.nextLoadPositionUs)
        // It is asked for all the while, and is there at once when it comes.
        late.silent = false
        player.goesOn(1)
        assertTrue(late.done)
    }

    @Test
    fun `nor does it after a jump`() {
        val late = subtitle(pieceUs = 100 * SEC)
        val player = Player(film, late)
        player.choose(true, true)
        player.goesOn()
        late.silent = true
        player.jump(3_000 * SEC)
        player.goesOn()
        assertEquals(50 * SEC, player.aheadUs)
        late.silent = false
        player.goesOn(1)
        assertTrue(late.loadedUs > 3_000 * SEC)
    }

    @Test
    fun `a subtitle that is chosen while the film is paused comes, too`() {
        val other = subtitle()
        val player = Player(film, other)
        player.choose(true, false)
        player.goesOn()
        val pieces = film.pieces
        player.choose(true, true)
        player.goesOn(3)
        assertTrue(other.done)
        assertTrue("${film.pieces}", film.pieces <= pieces + 1)
    }

    @Test
    fun `a large subtitle comes to its end while the film has all it may have`() {
        val large = subtitle(silent = true, pieceUs = 200 * SEC)
        val player = Player(film, large)
        player.choose(true, true)
        player.goesOn()
        val pieces = film.pieces
        large.silent = false
        player.goesOn(2)
        assertTrue(large.loadedUs > player.period.bufferedPositionUs)
        assertEquals(pieces, film.pieces)
    }

    @Test
    fun `a film that is loaded to its end`() {
        val late = subtitle(silent = true)
        val player = Player(film, late, fromUs = 5_980 * SEC)
        player.choose(true, true)
        player.goesOn()
        assertTrue(film.done)
        assertFalse(late.done)
        late.silent = false
        player.goesOn(1)
        assertTrue(late.done)
        assertEquals(C.TIME_END_OF_SOURCE, player.period.bufferedPositionUs)
        assertEquals(C.TIME_END_OF_SOURCE, player.period.nextLoadPositionUs)
        assertFalse(player.period.isLoading)
    }

    @Test
    fun `it is opened at the key frame before its place, if that is near`() {
        val player = Player(film, subtitle(), fromUs = 1_237 * SEC, backUs = 10 * SEC)
        assertEquals(1_230 * SEC, player.choose(true, true))
        assertEquals(1_230 * SEC, film.loadedUs)
        // Only the first time: a change of the language does not go back.
        player.atUs = 1_239 * SEC
        assertEquals(1_239 * SEC, player.choose(true, false))

        fun opened(fromSec: Long, backSec: Long, keysSec: Long) =
            Player(Part(MimeTypes.VIDEO_H264, 6_000 * SEC, SEC, keysSec * SEC), fromUs = fromSec * SEC, backUs = backSec * SEC).choose(true) / SEC
        assertEquals(1_237, opened(1_237, backSec = 2, keysSec = 10))
        assertEquals(1_237, opened(1_237, backSec = 0, keysSec = 10))
        assertEquals(1_230, opened(1_231, backSec = 2, keysSec = 10))
        assertEquals(1_237, opened(1_237, backSec = 10, keysSec = 100))
        assertEquals(0, opened(0, backSec = 10, keysSec = 10))
    }

    @Test
    fun `the subtitles begin where the film does`() {
        fun begins(fromSec: Long, backSec: Long = 10): Pair<Long, Long> {
            val lines = subtitle()
            val at = Player(film, lines, fromUs = fromSec * SEC, backUs = backSec * SEC).choose(true, true)
            return at / SEC to lines.loadedUs / SEC
        }
        assertEquals(0L to 0L, begins(7))
        assertEquals(10L to 10L, begins(17))
        assertEquals(7L to 7L, begins(7, backSec = 0))
        // One that is chosen later begins there.
        val other = subtitle()
        val player = Player(film, other, fromUs = 7 * SEC, backUs = 10 * SEC)
        player.choose(true, false)
        player.atUs = 5 * SEC
        player.choose(true, true)
        assertEquals(5 * SEC, other.loadedUs)
    }

    @Test
    fun `a jump ends at a key frame close by, or at the exact place`() {
        val period = FilmPeriod(merged(film, subtitle()))
        val near = SeekParameters(2 * SEC, 2 * SEC)
        fun jump(toSec: Long, by: SeekParameters = near) = period.getAdjustedSeekPositionUs(toSec * SEC, by) / SEC
        assertEquals(1_230, jump(1_231))
        assertEquals(1_230, jump(1_229))
        assertEquals(1_230, jump(1_232)) // the earliest place that is allowed, and a key frame
        assertEquals(1_235, jump(1_235))
        assertEquals(1_237, jump(1_237))
        assertEquals(1_230, jump(1_237, SeekParameters.PREVIOUS_SYNC))
        assertEquals(1_237, jump(1_237, SeekParameters.EXACT))
        assertEquals(0, jump(1))
    }

    @Test
    fun `while it is held it says that it loads`() {
        var held = true
        val period = FilmPeriod(merged(film), held = { held })
        assertTrue(period.isLoading)
        held = false
        assertFalse(period.isLoading)
    }

    @Test
    fun `playlists are left to Media3`() {
        assertFalse(isOneFile(null, MimeTypes.APPLICATION_M3U8))
        assertFalse(isOneFile(null, MimeTypes.APPLICATION_MPD))
        assertTrue(isOneFile(null, MimeTypes.VIDEO_MATROSKA))
    }
}
