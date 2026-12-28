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
    fun fineLinesBecomeGreyInsteadOfVanishing() {
        val lines = Bitmap().apply { allocN32Pixels(256, 128) }
        for (x in 0 until 256) lines.erase(if (x % 2 == 0) Color.BLACK else Color.WHITE, IRect.makeXYWH(x, 0, 1, 128))
        val small = shrunk(lines)
        for (x in 0 until 64) assertTrue(Color.getR(small.getColor(x, 16)) in 100..155, "column $x")
    }

    @Test
    fun aFineLineIsStillThereWhenThePictureIsMuchSmaller() {
        val lines = Bitmap().apply { allocN32Pixels(512, 256) }
        lines.erase(Color.BLACK)
        for (x in 0 until 512 step 8) lines.erase(Color.WHITE, IRect.makeXYWH(x, 0, 1, 256))
        val small = shrunk(lines)
        val seen = (0 until 64).map { Color.getR(small.getColor(it, 16)) }
        assertTrue(seen.all { it in 24..40 }, "$seen")
    }

    private fun shrunk(picture: Bitmap): Bitmap = runBlocking {
        val source = ImageSource(Buffer().write(Image.makeFromBitmap(picture).encodeToData()!!.bytes), FileSystem.SYSTEM)
        PictureDecoder(source, Options(PlatformContext.INSTANCE, Size(64, 32))).decode().image.toBitmap()
            .also { assertEquals(64 to 32, it.width to it.height) }
    }
}
