package dev.streamdl.app.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

// Who decodes a film: the device's chip, or the processor. A film of a 4K disc has a higher level than many a chip
// promises to keep up with, and an HDR film a profile it does not name; it plays them all the same. The processor
// promises everything, and shows a slide show. So a promise is not asked for: whatever is the chip's kind of film is
// the chip's, and the processor has those of another kind (10-bit H.264) and those the chip has failed on.

/** Films that both can decode. */
private val BOTH = setOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_VP9, MimeTypes.VIDEO_AV1)

/** The same pictures for a decoder; with what is said beside them of their brightness, or without. */
private val ALIKE = mapOf(
    MimeTypes.VIDEO_H265 to setOf(CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCProfileMain10HDR10, CodecProfileLevel.HEVCProfileMain10HDR10Plus),
    MimeTypes.VIDEO_VP9 to setOf(CodecProfileLevel.VP9Profile2, CodecProfileLevel.VP9Profile2HDR, CodecProfileLevel.VP9Profile2HDR10Plus),
    MimeTypes.VIDEO_AV1 to setOf(CodecProfileLevel.AV1ProfileMain10, CodecProfileLevel.AV1ProfileMain10HDR10, CodecProfileLevel.AV1ProfileMain10HDR10Plus),
)

/** HEVC with more colours than any chip takes (4:2:2, 4:4:4): Media3 does not know these profiles, and takes what it does not know for possible. */
private val MORE_COLOURS = Regex("(hvc1|hev1)\\.[ABC]?([4-57-9]|1\\d)\\..*")

/** Whether a decoder of [mime] that names the profiles [named] takes a film of [profile]. */
internal fun takesProfile(mime: String, profile: Int, named: Collection<Int>): Boolean =
    profile in named || ALIKE[mime]?.let { alike -> profile in alike && named.any { it in alike } } == true

/** The decoders of the device for a kind of video, without those of [failed]. Android's own, which run on the processor, only where there is no chip. */
@OptIn(UnstableApi::class)
internal fun chipFirst(failed: Set<String>) = MediaCodecSelector { mime, secure, tunneling ->
    val left = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filter { it.name !in failed }
    left.filter { it.hardwareAccelerated }.takeIf { mime in BOTH && it.isNotEmpty() } ?: left
}

private const val FOUR_K = 4096L * 2304

/**
 * Whether there is memory for pictures of this size on the processor. The decoder has some sixteen of them at a time (those that others
 * are made from, one for each thread, and those that wait), and of 10 bits a point takes three bytes. Of 8K that is 1.6 GB: a television
 * of 2 GB then closes the app, and most of what else is open. 4K is always tried, and a size that is not known.
 */
internal fun fitsTheProcessor(width: Int, height: Int, totalMemory: Long, is64Bit: Boolean): Boolean {
    val points = width.toLong() * height
    return points <= FOUR_K || is64Bit && points * 3 * 16 <= totalMemory / 4
}

internal fun fitsTheProcessor(context: Context, width: Int, height: Int): Boolean {
    val memory = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
    return fitsTheProcessor(width, height, memory.totalMem, Process.is64Bit())
}

/** A chip of the device says that it takes 8K, or the processor can have it. */
@OptIn(UnstableApi::class)
internal fun plays8K(context: Context): Boolean = fitsTheProcessor(context, 7680, 4320) || try {
    listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_VP9).any { mime ->
        MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false).any { it.hardwareAccelerated && it.isVideoSizeAndRateSupportedV21(7680, 4320, 24.0) }
    }
} catch (_: MediaCodecUtil.DecoderQueryException) {
    true
}

@OptIn(UnstableApi::class)
private fun MediaCodecInfo.isFor(context: Context, format: Format): Boolean {
    if (!hardwareAccelerated || format.codecs?.matches(MORE_COLOURS) == true) return false
    if (isFormatFunctionallySupported(context, format)) return true
    val profile = CodecSpecificDataUtil.getCodecProfileAndLevel(format)?.first ?: return false
    return mimeType == format.sampleMimeType && takesProfile(mimeType, profile, profileLevels.map { it.profile })
}

/** [renderer] decodes on the processor: it steps back from every film that a chip among [decoders] takes. */
@OptIn(UnstableApi::class)
internal class OnTheProcessor(private val context: Context, private val decoders: MediaCodecSelector, renderer: Renderer) : ForwardingRenderer(renderer) {
    private val all = renderer.capabilities

    private val rest = object : RendererCapabilities by all {
        override fun supportsFormat(format: Format): Int {
            if (!fitsTheProcessor(context, format.width, format.height)) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
            val support = all.supportsFormat(format)
            // (Of two that say this the first is taken, and that is the one with the chip.)
            return if (RendererCapabilities.getFormatSupport(support) == C.FORMAT_HANDLED && chipTakes(format)) RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES) else support
        }

        // (The default methods of the interface are not delegated.)
        override fun setListener(listener: RendererCapabilities.Listener) = all.setListener(listener)
        override fun clearListener() = all.clearListener()
    }

    override fun getCapabilities(): RendererCapabilities = rest

    private fun chipTakes(format: Format): Boolean = listOfNotNull(format.sampleMimeType, MediaCodecUtil.getAlternativeCodecMimeType(format)).any { mime ->
        try {
            decoders.getDecoderInfos(mime, false, false).any { it.isFor(context, format) }
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            false
        }
    }
}
