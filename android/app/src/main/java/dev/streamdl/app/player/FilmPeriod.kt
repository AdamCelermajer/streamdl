package dev.streamdl.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

// What is done differently from Media3 while a film and the subtitle files that go with it are loaded.

/** The sources of [all]. A video that is one file is loaded by the rules of [FilmPeriod]; HLS and DASH as Media3 does it. */
@OptIn(UnstableApi::class)
internal class FilmSources(private val all: MediaSource.Factory) : MediaSource.Factory by all {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val source = all.createMediaSource(mediaItem)
        val opened = mediaItem.localConfiguration ?: return source
        return if (isOneFile(opened.uri, opened.mimeType)) FilmMediaSource(source) else source
    }
}

/** Not a playlist, as far as its address and its type tell: by the same rule Media3 chooses what reads it. */
@OptIn(UnstableApi::class)
internal fun isOneFile(uri: Uri?, mimeType: String?): Boolean =
    (uri != null || mimeType != null) && Util.inferContentTypeForUriAndMimeType(uri ?: Uri.EMPTY, mimeType) == C.CONTENT_TYPE_OTHER

@OptIn(UnstableApi::class)
private class FilmMediaSource(source: MediaSource) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        FilmPeriod(super.createPeriod(id, allocator, startPositionUs))

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as FilmPeriod).period)
}

/**
 * A film and its subtitle files ([period]).
 *
 * Media3 loads whatever has come least far, and nothing else: while the server of a subtitle does not answer, not one more
 * byte of the film is read, and it stops. Here all of them are loaded at once, and how far it is loaded is how far the film is.
 */
@OptIn(UnstableApi::class)
internal class FilmPeriod(val period: MediaPeriod) : MediaPeriod by period, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null

    /** The tracks were chosen once: before that nobody may ask how far it is loaded. */
    private var chosen = false

    // (These have a body in Java, and `by` leaves them out.)
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> = period.getStreamKeys(trackSelections)
    override fun setUsesStreamPrerollFlags() = period.setUsesStreamPrerollFlags()
    override fun setEndPositionUs(endPositionUs: Long): Long = period.setEndPositionUs(endPositionUs)

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        period.prepare(this, positionUs)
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
        val at = period.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
        // The language of the subtitles was changed: the player asks for more only when the film needs some.
        if (chosen) loadLowest()
        chosen = true
        return at
    }

    override fun getNextLoadPositionUs(): Long = period.bufferedPositionUs

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean =
        period.continueLoading(loadingInfo.buildUpon().setPlaybackPositionUs(EVERYTHING).build())

    /** Only what has come least far goes on. */
    private fun loadLowest() {
        period.continueLoading(LoadingInfo.Builder().build())
    }

    private companion object {
        /** What lies before the place in the film is loaded at once; this is behind all of it. */
        const val EVERYTHING = Long.MAX_VALUE - 1
    }
}
