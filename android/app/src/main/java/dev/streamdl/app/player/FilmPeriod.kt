package dev.streamdl.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

// What is done differently from Media3 while a film and the subtitle files that go with it are loaded.

/** The sources of [all]. A video that is one file is loaded by the rules of [FilmPeriod], which [held] and [kept] are for; HLS and DASH as Media3 does it. */
@OptIn(UnstableApi::class)
internal class FilmSources(private val all: MediaSource.Factory, private val held: () -> Boolean = { false }, private val kept: KeptTracks? = null) : MediaSource.Factory by all {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val source = all.createMediaSource(mediaItem)
        val opened = mediaItem.localConfiguration ?: return source
        return if (isOneFile(opened.uri, opened.mimeType)) FilmMediaSource(source, (opened.tag as? StartsBefore)?.us ?: 0, held, kept) else source
    }
}

/** The tag of a video that may be opened at the key frame before its place, if that is no more than so far back. */
internal class StartsBefore(ms: Long) {
    val us = ms * 1000
}

/** Not a playlist, as far as its address and its type tell: by the same rule Media3 chooses what reads it. */
@OptIn(UnstableApi::class)
internal fun isOneFile(uri: Uri?, mimeType: String?): Boolean =
    (uri != null || mimeType != null) && Util.inferContentTypeForUriAndMimeType(uri ?: Uri.EMPTY, mimeType) == C.CONTENT_TYPE_OTHER

@OptIn(UnstableApi::class)
private class FilmMediaSource(source: MediaSource, private var backUs: Long, private val held: () -> Boolean, private val kept: KeptTracks?) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod {
        kept?.forget()
        return FilmPeriod(super.createPeriod(id, allocator, startPositionUs), backUs, held, kept).also {
            // Opened once more (another decoder takes over): somebody is watching, and it goes on where it was.
            backUs = minOf(backUs, AGAIN_US)
        }
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as FilmPeriod).period)

    private companion object {
        const val AGAIN_US = 2_000_000L
    }
}

/**
 * A film and its subtitle files ([period]).
 *
 * Media3 loads whatever has come least far, and nothing else: while the server of a subtitle does not answer, not one more
 * byte of the film is read, and it stops. Here all of them are loaded at once, and how far it is loaded is how far the film is.
 *
 * It is opened at the key frame before its place, if that is not more than [backUs] back: the first picture is there without
 * all those between the two being decoded for nobody.
 *
 * While it is [held] it says that it still loads: once nothing loads, Media3 plays what is there, whatever [FilmLoadControl] says.
 *
 * It tells [kept] which tracks are chosen, and loads again from the place where the film is if one of them was left out until then.
 */
@OptIn(UnstableApi::class)
internal class FilmPeriod(
    val period: MediaPeriod,
    private val backUs: Long = 0,
    private val held: () -> Boolean = { false },
    private val kept: KeptTracks? = null,
) : MediaPeriod by period, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null

    /** The tracks were chosen once: before that nobody may ask how far it is loaded. */
    private var chosen = false

    // (These have a body in Java, and `by` leaves them out.)
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> = period.getStreamKeys(trackSelections)
    override fun setUsesStreamPrerollFlags() = period.setUsesStreamPrerollFlags()
    override fun setEndPositionUs(endPositionUs: Long): Long = period.setEndPositionUs(endPositionUs)

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        // Only subtitle files keep this place, and leave out all lines before it. Where they are to begin [selectTracks] tells them,
        // but Media3 does not pass that on if it is 0.
        period.prepare(this, 0)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        // The film can have all it may have, or be paused: what is missing of a subtitle comes all the same.
        if (chosen && period.nextLoadPositionUs < period.bufferedPositionUs) loadLowest()
        callback?.onContinueLoadingRequested(this)
    }

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val from = if (chosen || selections.all { it == null }) positionUs else startFrom(positionUs)
        var at = period.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, from)
        if (kept?.choose(places(selections)) == true) {
            // Media3 goes to a place that is loaded without loading anything, so first to one that never is.
            period.seekToUs(NOWHERE)
            at = period.seekToUs(at)
            for (i in streams.indices) if (streams[i] != null) streamResetFlags[i] = true
        }
        // The language of the subtitles was changed: the player asks for more only when the film needs some.
        if (chosen) loadLowest()
        chosen = true
        return at
    }

    /** The chosen tracks by their place in the file: Media3 names the tracks of one file so. */
    private fun places(selections: Array<ExoTrackSelection?>): Map<Int, Format> =
        selections.filterNotNull().mapNotNull { chosen -> chosen.trackGroup.id.toIntOrNull()?.let { it to chosen.selectedFormat } }.toMap()

    private fun startFrom(positionUs: Long): Long {
        if (positionUs <= 0 || backUs <= 0) return positionUs
        val key = period.getAdjustedSeekPositionUs(positionUs, SeekParameters.PREVIOUS_SYNC)
        return if (positionUs - key in 0..backUs) key else positionUs
    }

    /**
     * Where a jump ends: at a key frame close by. If there is none, Media3 goes to the earliest place that is still allowed, and
     * nothing is won by that: the pictures before it are decoded all the same. Then it is the exact place.
     */
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long {
        val at = period.getAdjustedSeekPositionUs(positionUs, seekParameters)
        val none = at == positionUs - seekParameters.toleranceBeforeUs && period.getAdjustedSeekPositionUs(at, SeekParameters.PREVIOUS_SYNC) != at
        return if (none) positionUs else at
    }

    override fun getNextLoadPositionUs(): Long = period.bufferedPositionUs

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean =
        period.continueLoading(loadingInfo.buildUpon().setPlaybackPositionUs(EVERYTHING).build())

    override fun isLoading(): Boolean = held() || period.isLoading

    /** Only what has come least far goes on. */
    private fun loadLowest() {
        period.continueLoading(LoadingInfo.Builder().build())
    }

    private companion object {
        /** What lies before the place in the film is loaded at once; this is behind all of it. */
        const val EVERYTHING = Long.MAX_VALUE - 1

        /** Before the first picture. */
        const val NOWHERE = -1L
    }
}
