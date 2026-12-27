package dev.streamdl.app.desktop

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmoothPicturesTest {
    @Test
    fun fineLinesBecomeGreyInsteadOfVanishing() {
        val lines = Bitmap().apply { allocN32Pixels(256, 128) }
        for (x in 0 until 256) lines.erase(if (x % 2 == 0) Color.BLACK else Color.WHITE, org.jetbrains.skia.IRect.makeXYWH(x, 0, 1, 128))
        val small = Image.makeFromBitmap(lines).shrunk(64, 32)
        assertEquals(64 to 32, small.width to small.height)
        for (x in 0 until 64) assertTrue(Color.getR(small.getColor(x, 16)) in 100..155, "column $x")
    }
}
