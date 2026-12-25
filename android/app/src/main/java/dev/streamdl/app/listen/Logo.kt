package dev.streamdl.app.listen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val SIZE = 512

/** The logo of what is listened to, for the notification and the lock screen: whole, on a square. Null: it has none. */
internal fun squareLogo(context: Context, scope: CoroutineScope, address: String?): ListenableFuture<Bitmap>? {
    if (address == null || !(address.startsWith("http://") || address.startsWith("https://"))) return null
    val result = SettableFuture.create<Bitmap>()
    scope.launch {
        try {
            // The app's own loader: its cache and its limits (see pictureFetcher).
            val request = ImageRequest.Builder(context).data(address).size(SIZE).allowHardware(false).build()
            val picture = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
            if (picture == null) result.setException(IllegalStateException("no picture")) else result.set(onSquare(picture))
        } catch (t: Throwable) {
            result.setException(IllegalStateException("no picture"))
            throw t
        }
    }
    return result
}

/** The system cuts a square out of the middle: of a wide logo only its middle letters would be left. */
private fun onSquare(picture: Bitmap): Bitmap {
    val wide = maxOf(picture.width, picture.height).toFloat()
    if (minOf(picture.width, picture.height) >= wide * 0.9f && !picture.hasAlpha()) return picture
    val square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    val scale = SIZE * 0.8f / wide
    val w = picture.width * scale
    val h = picture.height * scale
    Canvas(square).apply {
        // As behind the logos in the app (LogoTile): light and dark ones show on it.
        drawColor(0xFF575048.toInt())
        drawBitmap(picture, null, RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
    }
    return square
}

/**
 * Gives the session [logo], whatever the metadata say: they do not name its address, since other
 * apps can read them and an addon's addresses can hold keys.
 */
@OptIn(UnstableApi::class)
internal class LogoLoader(private val logo: () -> ListenableFuture<Bitmap>?) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = true

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        BitmapFactory.decodeByteArray(data, 0, data.size)?.let { Futures.immediateFuture(it) } ?: Futures.immediateFailedFuture(IllegalArgumentException("no picture"))

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = Futures.immediateFailedFuture(UnsupportedOperationException())

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? = logo()
}
