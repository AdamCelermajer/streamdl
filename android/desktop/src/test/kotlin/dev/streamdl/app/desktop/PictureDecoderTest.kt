package dev.streamdl.app.desktop

import coil3.PlatformContext
import coil3.decode.ImageSource
import coil3.request.Options
import coil3.size.Size
import coil3.toBitmap
import dev.streamdl.app.platform.PictureDecoder
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PictureDecoderTest {
    @Test
    fun fineLinesBecomeGreyInsteadOfVanishing() = runBlocking {
        val lines = Bitmap().apply { allocN32Pixels(256, 128) }
        for (x in 0 until 256) lines.erase(if (x % 2 == 0) Color.BLACK else Color.WHITE, IRect.makeXYWH(x, 0, 1, 128))
        val source = ImageSource(Buffer().write(Image.makeFromBitmap(lines).encodeToData()!!.bytes), FileSystem.SYSTEM)
        val small = PictureDecoder(source, Options(PlatformContext.INSTANCE, Size(64, 32))).decode().image.toBitmap()
        assertEquals(64 to 32, small.width to small.height)
        for (x in 0 until 64) assertTrue(Color.getR(small.getColor(x, 16)) in 100..155, "column $x")
    }
}
