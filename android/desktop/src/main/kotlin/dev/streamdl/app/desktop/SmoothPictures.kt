package dev.streamdl.app.desktop

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Dimension
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect

/** Makes a picture as small as it is shown from all of its pixels. Coil's own way leaves most of them out: lines become jagged. */
internal class SmoothPictures(private val source: ImageSource, private val options: Options) : Decoder {
    override suspend fun decode(): DecodeResult =
        Image.makeFromEncoded(source.source().use { it.readByteArray() }).use { image ->
            val scale = DecodeUtils.computeSizeMultiplier(
                image.width, image.height, options.size.width.or(image.width), options.size.height.or(image.height), options.scale, options.maxBitmapSize,
            ).coerceAtMost(1.0)
            val bitmap = image.shrunk((image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1))
            DecodeResult(bitmap.asImage(), isSampled = scale < 1.0)
        }

    private fun Dimension.or(whole: Int) = if (this is Dimension.Pixels) px else whole

    object Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder = SmoothPictures(result.source, options)
    }
}

internal fun Image.shrunk(width: Int, height: Int): Bitmap {
    val bitmap = Bitmap()
    bitmap.allocN32Pixels(width, height)
    val all = Rect.makeWH(this.width.toFloat(), this.height.toFloat())
    Canvas(bitmap).use { it.drawImageRect(this, all, Rect.makeWH(width.toFloat(), height.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true) }
    bitmap.setImmutable()
    return bitmap
}
