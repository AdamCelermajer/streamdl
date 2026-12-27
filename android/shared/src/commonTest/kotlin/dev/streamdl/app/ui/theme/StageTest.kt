package dev.streamdl.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StageTest {
    private fun picture(vararg parts: Pair<Long, Int>) = parts.flatMap { (color, many) -> List(many) { color.toInt() } }.toIntArray()

    @Test
    fun aPictureWithoutColourThrowsNoLight() {
        assertNull(glowOf(picture(0xFF808080 to 400, 0xFF202020 to 176)))
        assertNull(glowOf(IntArray(0)))
    }

    @Test
    fun theLightHasThePicturesColour() {
        val blue = assertNotNull(glowOf(picture(0xFF2060C0 to 576)))
        assertTrue(blue.blue > blue.red)
        val orange = assertNotNull(glowOf(picture(0xFFE07020 to 380, 0xFF2060C0 to 196)))
        assertTrue(orange.red > orange.blue)
    }

    @Test
    fun darkLetteringIsMadeReadable() {
        assertEquals(Letters.InPaper, lettersOf(picture(0xFF000000 to 100, 0x00000000L to 300)))
        assertEquals(Letters.AsDrawn, lettersOf(picture(0xFFFFFFFF to 100, 0x00000000L to 300)))
        assertEquals(Letters.Brighter, lettersOf(picture(0xFF3A0A60 to 100, 0x00000000L to 300)))
        assertNull(lettersOf(picture(0x00000000L to 300)))
    }

    @Test
    fun aGreyDrawingCanTakeAnyColour() {
        assertTrue(isPlain(picture(0xFFFFFFFF to 100, 0x00000000L to 300)))
        assertFalse(isPlain(picture(0xFFE02020 to 100, 0x00000000L to 300)))
        // A solid tile is no drawing.
        assertFalse(isPlain(picture(0xFFFFFFFF to 400)))
    }

    @Test
    fun wordsOverABrightPictureNeedMoreShade() {
        val dark = IntArray(32 * 18) { 0xFF101418.toInt() }
        val snow = IntArray(32 * 18) { 0xFFE8F0F8.toInt() }
        assertFalse(brightnessOf(32, 18, dark).bright)
        assertTrue(brightnessOf(32, 18, snow).bright)
    }

    @Test
    fun wordsCanBeReadOnTheRoomAndOnTheLight() {
        fun contrast(a: Color, b: Color): Float {
            val (x, y) = listOf(a, b).map { it.luminanceOf() + 0.05f }.sortedDescending()
            return x / y
        }
        for (words in listOf(Stage.Paper, Stage.Read, Stage.Mid, Stage.Dim)) assertTrue(contrast(words, Stage.Room) >= 4.5f)
        for (light in listOf(0xFFF6BB88, 0xFFFDE7D0, 0xFFF8D8B6, 0xFFFBE0C6)) for (ink in listOf(Stage.Ink, Stage.InkSoft)) assertTrue(contrast(ink, Color(light)) >= 4.5f)
    }

    private fun Color.luminanceOf(): Float {
        fun line(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        return 0.2126f * line(red) + 0.7152f * line(green) + 0.0722f * line(blue)
    }
}
