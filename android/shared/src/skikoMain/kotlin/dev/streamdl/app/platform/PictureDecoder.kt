package dev.streamdl.app.platform

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.impl.use

/**
 * Pictures of the web in the size they are shown in, on the desktop and on iOS. Coil's own decoder leaves out rows and
 * columns to make one smaller (letters and thin lines break), and unpacks up to 64 of them at once, each in its full size.
 */
class PictureDecoder(private val source: ImageSource, private val options: Options) : Decoder {
    override suspend fun decode(): DecodeResult = withContext(few) {
        Image.makeFromEncoded(source.source().use { it.readByteArray() }).use { image ->
            val wanted = DecodeUtils.computeDstSize(image.width, image.height, options.size, options.scale, options.maxBitmapSize)
            val scale = DecodeUtils.computeSizeMultiplier(image.width, image.height, wanted.first, wanted.second, options.scale, options.maxBitmapSize)
                .let { if (options.precision == Precision.INEXACT) it.coerceAtMost(1.0) else it }
            val bitmap = Bitmap()
            bitmap.allocN32Pixels((scale * image.width).toInt().coerceAtLeast(1), (scale * image.height).toInt().coerceAtLeast(1))
            Canvas(bitmap).use { canvas ->
                canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(bitmap.width.toFloat(), bitmap.height.toFloat()), smooth, null, false)
            }
            // (So that it goes to the graphics chip once, and not at each frame.)
            bitmap.setImmutable()
            DecodeResult(bitmap.asImage(), isSampled = scale < 1)
        }
    }

    object Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder = PictureDecoder(result.source, options)
    }

    private companion object {
        val few = Dispatchers.Default.limitedParallelism(4)
        val smooth = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)
    }
}
