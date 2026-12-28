package dev.streamdl.app.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

// What is done differently from Media3 when the file of a film is read. All of it is about films from discs: they have
// many subtitles that are pictures, sound in tiny pieces, and a second layer of Dolby Vision that hardly any device knows.

/**
 * The subtitles inside a video, except those that are pictures. Media3 would unpack each picture of each language while it
 * reads the film, and pack it again as a PNG; so these are left as they are, and only the language that is shown is
 * unpacked, once (the text renderer is told in [PlayerRenderers]).
 */
@OptIn(UnstableApi::class)
internal class TextSubtitles : SubtitleParser.Factory {
    private val all = DefaultSubtitleParserFactory()

    override fun supportsFormat(format: Format) = format.sampleMimeType !in PICTURES && all.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format) = all.getCueReplacementBehavior(format)
    override fun create(format: Format): SubtitleParser = all.create(format)

    private companion object {
        val PICTURES = setOf(MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_VOBSUB, MimeTypes.APPLICATION_DVBSUBS)
    }
}

/** Whether the device has a decoder for both layers of a Dolby Vision disc. */
@OptIn(UnstableApi::class)
internal fun takesBothLayers(): Boolean =
    try {
        MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
            .any { decoder -> decoder.profileLevels.any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheDtb } }
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    }

/** A Dolby Vision disc as the HDR10 film that its first layer is: any decoder of HEVC skips the second. */
@OptIn(UnstableApi::class)
internal fun firstLayer(format: Format): Format =
    if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && format.codecs?.matches(BOTH_LAYERS) == true) {
        format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
    } else {
        format
    }

private val BOTH_LAYERS = Regex("dv(he|h1)\\.0?7(\\..*)?")

/** Media3's readers of files, with [firstLayer] in place of a disc's two where the device needs that. */
@OptIn(UnstableApi::class)
internal class FilmExtractors(private val oneLayer: Boolean) : ExtractorsFactory {
    private val all = DefaultExtractorsFactory()

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean) = apply {
        all.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory) = apply { all.setSubtitleParserFactory(subtitleParserFactory) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int) = apply {
        all.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs)
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean) = apply { all.setParseHagcMetadata(parseHagcMetadata) }

    override fun createExtractors(): Array<Extractor> = all.createExtractors().changed()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        all.createExtractors(uri, responseHeaders).changed()

    private fun Array<out Extractor>.changed(): Array<Extractor> = Array(size) { if (oneLayer) OneLayer(this[it]) else this[it] }

    private class OneLayer(private val reader: Extractor) : Extractor by reader {
        override fun getSniffFailureDetails() = reader.sniffFailureDetails
        override fun getUnderlyingImplementation(): Extractor = reader.underlyingImplementation

        override fun init(output: ExtractorOutput) = reader.init(
            object : ExtractorOutput by output {
                private val tracks = HashMap<Int, TrackOutput>()

                override fun track(id: Int, type: Int): TrackOutput =
                    if (type == C.TRACK_TYPE_VIDEO) tracks.getOrPut(id) { Video(output.track(id, type)) } else output.track(id, type)
            },
        )
    }

    private class Video(private val track: TrackOutput) : TrackOutput by track {
        override fun format(format: Format) = track.format(firstLayer(format))
        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)
    }
}

/**
 * [source] for a file on this device, read ahead in pieces of [PIECE]. A film's file is read in requests of a few bytes, thousands
 * a second where the sound is TrueHD, and each would be a call to the system. What is asked for in large pieces goes past this.
 */
@OptIn(UnstableApi::class)
internal class ReadAhead(private val source: DataSource) : DataSource by source {
    private val piece = ByteArray(PIECE)
    private var at = 0
    private var end = 0

    override fun open(dataSpec: DataSpec): Long {
        at = 0
        end = 0
        return source.open(dataSpec)
    }

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (at == end) {
            if (length >= LARGE) return source.read(buffer, offset, length)
            val got = source.read(piece, 0, PIECE)
            if (got == C.RESULT_END_OF_INPUT) return got
            at = 0
            end = got
        }
        val n = minOf(length, end - at)
        System.arraycopy(piece, at, buffer, offset, n)
        at += n
        return n
    }

    private companion object {
        const val PIECE = 64 * 1024
        const val LARGE = 16 * 1024
    }
}
