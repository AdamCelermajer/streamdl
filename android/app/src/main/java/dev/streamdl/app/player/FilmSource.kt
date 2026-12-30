package dev.streamdl.app.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

// What is done differently from Media3 when the file of a film is read. All of it is about films from discs: they have
// many subtitles that are pictures, sound in tiny pieces, and a second layer of Dolby Vision that hardly any device knows.
// And the rate of its pictures is read, which Media3 says only for some kinds of files.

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
}

private val PICTURES = setOf(MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_VOBSUB, MimeTypes.APPLICATION_DVBSUBS)

/**
 * What is kept of a film while it is read: the tracks that are chosen, and all that is only text. The sound of the other languages
 * and subtitles that are pictures would take a large part of the memory; text takes next to none, and is there at once when it is
 * chosen. (Media3 can leave out all that is not chosen. Then it begins the picture anew for each other subtitle, and shows none at
 * all where the film is loaded already: it takes the new one for loaded too.)
 *
 * One for each player. A track is known by its place in the file.
 */
@OptIn(UnstableApi::class)
internal class KeptTracks {
    /** Null: nothing is chosen yet, and all is kept. */
    @Volatile private var chosen: Set<Int>? = null

    fun keeps(track: Int): Boolean = chosen?.contains(track) != false

    /** Another film. */
    fun forget() {
        chosen = null
    }

    /** From now on these. True: one of them was left out until now, and is missing in what is loaded. */
    fun choose(tracks: Map<Int, Format>): Boolean {
        val before = chosen
        chosen = tracks.keys.toSet()
        return before != null && tracks.any { (track, format) -> track !in before && isLarge(format) }
    }

    companion object {
        fun isLarge(format: Format) = MimeTypes.isAudio(format.sampleMimeType) || MimeTypes.isVideo(format.sampleMimeType) || format.sampleMimeType in PICTURES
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

/**
 * Media3's readers of files, with [firstLayer] in place of a disc's two where the device needs that ([oneLayer]).
 * [onRate] is told once for a file, from a thread that loads, how many pictures a second its video has, if they come steadily:
 * as soon as the file says it, else after some pictures. Not for a short one: a screen is not changed for a few minutes.
 * [kept] says which tracks are passed on (null: all).
 */
@OptIn(UnstableApi::class)
internal class FilmExtractors(private val oneLayer: Boolean, private val onRate: ((Float) -> Unit)? = null, private val kept: KeptTracks? = null) : ExtractorsFactory {
    private val all = DefaultExtractorsFactory()

    // What [all] makes its reader of Matroska files with: [FilmMatroska] gets the same.
    private var subtitles: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var matroskaFlags = 0

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean) = apply {
        all.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        flag(MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA, !textTrackTranscodingEnabled)
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory) = apply {
        all.setSubtitleParserFactory(subtitleParserFactory)
        subtitles = subtitleParserFactory
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int) = apply {
        all.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs)
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean) = apply {
        all.setParseHagcMetadata(parseHagcMetadata)
        flag(MatroskaExtractor.FLAG_DISABLE_HAGC_METADATA, !parseHagcMetadata)
    }

    private fun flag(flag: Int, on: Boolean) {
        matroskaFlags = if (on) matroskaFlags or flag else matroskaFlags and flag.inv()
    }

    override fun createExtractors(): Array<Extractor> = all.createExtractors().changed()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        all.createExtractors(uri, responseHeaders).changed()

    private fun Array<out Extractor>.changed(): Array<Extractor> = Array(size) {
        val reader = this[it]
        when {
            onRate != null -> FilmExtractor(if (reader is MatroskaExtractor) FilmMatroska(subtitles, matroskaFlags) else reader)
            oneLayer || kept != null -> FilmExtractor(reader)
            else -> reader
        }
    }

    private inner class FilmExtractor(private val reader: Extractor) : Extractor by reader {
        private val rate = onRate?.let(::Rate)
        private val checked = ArrayList<Kept>()

        override fun getSniffFailureDetails() = reader.sniffFailureDetails
        override fun getUnderlyingImplementation(): Extractor = reader.underlyingImplementation

        override fun init(output: ExtractorOutput) = reader.init(
            object : ExtractorOutput by output {
                private val tracks = HashMap<Int, TrackOutput>()

                override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) {
                    val track = output.track(id, type).let { if (kept != null) Kept(it, tracks.size, kept).also(checked::add) else it }
                    if (type == C.TRACK_TYPE_VIDEO) Video(track, rate) { (reader as? FilmMatroska)?.rates?.get(id) } else track
                }

                override fun seekMap(seekMap: SeekMap) {
                    output.seekMap(seekMap)
                    rate?.lasts(seekMap.durationUs)
                }
            },
        )

        override fun seek(position: Long, timeUs: Long) {
            reader.seek(position, timeUs)
            rate?.pictures?.jumped()
            checked.forEach(Kept::jumped)
        }
    }

    /** Passes on what [kept] keeps, whole samples only. */
    private class Kept(private val track: TrackOutput, private val place: Int, private val kept: KeptTracks) : TrackOutput {
        private val nowhere = DiscardingTrackOutput()
        private var large = false

        /** Where the sample goes that is read now. */
        private var to: TrackOutput? = null

        fun jumped() {
            to = null
        }

        private fun to(): TrackOutput = to ?: (if (large && !kept.keeps(place)) nowhere else track).also { to = it }

        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

        override fun format(format: Format) {
            large = KeptTracks.isLarge(format)
            track.format(format)
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            to().sampleData(input, length, allowEndOfInput, sampleDataPart)

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = to().sampleData(data, length, sampleDataPart)

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            to().sampleMetadata(timeUs, flags, size, offset, cryptoData)
            // (With an offset: a part of the next one is here already.)
            if (offset == 0) to = null
        }
    }

    /** [named]: the rate that the file says beside the format. */
    private inner class Video(private val track: TrackOutput, private val rate: Rate?, private val named: () -> Float?) : TrackOutput by track {
        override fun format(format: Format) {
            track.format(if (oneLayer) firstLayer(format) else format)
            (named() ?: knownRate(format.frameRate.toDouble()))?.let { rate?.found(it) }
        }

        override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            if (rate?.isOpen == true) rate.pictures.add(timeUs)?.let(rate::found)
        }
    }

    /** What is known of the rate of one file. It is told when its length is known, too: the player does not begin before that either. */
    private class Rate(private val tell: (Float) -> Unit) {
        val pictures = RateFinder()
        private var rate: Float? = null
        private var long: Boolean? = null
        private var told = false

        /** Nobody has said it yet, and it is wanted. */
        val isOpen get() = rate == null && long != false

        fun found(fps: Float) {
            if (rate == null) rate = fps
            say()
        }

        /** (What is on air has no length.) */
        fun lasts(durationUs: Long) {
            long = durationUs !in 1 until SHORT_US
            say()
        }

        private fun say() {
            val fps = rate ?: return
            if (told || long != true) return
            told = true
            tell(fps)
        }
    }

    private companion object {
        /** Android's own advice is not to change the screen for a video of a few minutes. */
        const val SHORT_US = 10 * 60 * 1_000_000L
    }
}

/** Media3's reader of Matroska files, which keeps to itself for how long the file says a picture stands. */
@OptIn(UnstableApi::class)
private class FilmMatroska(subtitles: SubtitleParser.Factory, flags: Int) : MatroskaExtractor(subtitles, flags) {
    /** The rate of each track that names one that films have, by the number of the track. */
    val rates = HashMap<Int, Float>()
    private var track = 0
    private var standsNs = 0L

    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
        super.startMasterElement(id, contentPosition, contentSize)
        if (id == TRACK_ENTRY) standsNs = 0
    }

    override fun integerElement(id: Int, value: Long) {
        super.integerElement(id, value)
        when (id) {
            TRACK_NUMBER -> track = value.toInt()
            DEFAULT_DURATION -> standsNs = value
        }
    }

    override fun endMasterElement(id: Int) {
        // Before the reader says the format of the track.
        if (id == TRACK_ENTRY && standsNs > 0) knownRate(1e9 / standsNs)?.let { rates[track] = it }
        super.endMasterElement(id)
    }

    private companion object {
        const val TRACK_ENTRY = 0xAE
        const val TRACK_NUMBER = 0xD7
        const val DEFAULT_DURATION = 0x23E383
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
