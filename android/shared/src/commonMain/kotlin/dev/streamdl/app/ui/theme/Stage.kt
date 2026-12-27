package dev.streamdl.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * What a television page is painted with. The app's sign is a lit window in a dark room, with a cat in it, and the pages
 * are that room: nearly black and without a colour of their own, so that every picture keeps its own. Only what the
 * remote is on is lit (see Lamp.kt).
 */
object Stage {
    /** The only ground there is, and the colour of every shade over a picture. */
    val Room = Color(0xFF0D0B0A)

    /** A card whose picture is not there yet; a panel. */
    val Card = Color(0xFF1B1816)
    val Panel = Color(0xFF282320)

    val Paper = Color(0xFFF7F0E6)
    val Read = Color(0xFFD3CCC2)
    val Mid = Color(0xFFBDB6AD)
    val Dim = Color(0xFF958E86)

    /** Progress, the line under the place that is open, a star, a count. Never the focus. */
    val Lamp = Color(0xFFFAB274)

    /** Words on what is lit, and the second line of them. */
    val Ink = Color(0xFF1D130B)
    val InkSoft = Color(0xFF4A3423)

    /** A button the remote is not on. */
    val Rest = Paper.copy(alpha = 0.13f)
}

private const val TAU = 2 * PI
private const val DEGREES = 360.0
private const val BINS = 24

private fun linear(channel: Int): Double = (channel / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

private fun encoded(value: Double): Float = (if (value <= 0.0031308) 12.92 * value else 1.055 * value.pow(1 / 2.4) - 0.055).coerceIn(0.0, 1.0).toFloat()

/** Lightness, chroma and hue as the eye sees them (OKLCH). */
private class Tone(val light: Double, val chroma: Double, val hue: Double)

private fun toneOf(argb: Int): Tone {
    val r = linear(argb shr 16 and 255)
    val g = linear(argb shr 8 and 255)
    val b = linear(argb and 255)
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    val x = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s
    val y = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
    return Tone(0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s, hypot(x, y), (atan2(y, x) / TAU * DEGREES + DEGREES) % DEGREES)
}

/** As much of [chroma] as a screen can show. */
private fun colorOf(light: Double, chroma: Double, hue: Double): Color {
    var c = chroma
    while (true) {
        val x = c * cos(hue / DEGREES * TAU)
        val y = c * sin(hue / DEGREES * TAU)
        val l = (light + 0.3963377774 * x + 0.2158037573 * y).pow(3)
        val m = (light - 0.1055613458 * x - 0.0638541728 * y).pow(3)
        val s = (light - 0.0894841775 * x - 1.291485548 * y).pow(3)
        val r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
        val g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
        val b = -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s
        if (c <= 0 || (minOf(r, g, b) >= -0.0001 && maxOf(r, g, b) <= 1.0001)) return Color(encoded(r), encoded(g), encoded(b))
        c -= 0.004
    }
}

/** The light a picture without a still throws into the room, from a few of its pixels; null: it has no colour to speak of. */
internal fun glowOf(pixels: IntArray): Color? {
    val weight = DoubleArray(BINS)
    val east = DoubleArray(BINS)
    val north = DoubleArray(BINS)
    for (pixel in pixels) {
        val tone = toneOf(pixel)
        if (tone.light !in 0.12..0.97 || tone.chroma < 0.025) continue
        // Faces are in nearly every picture, and would make every film brown.
        val skin = tone.hue in 32.0..78.0 && tone.chroma < 0.11
        val w = tone.chroma * min(1.0, tone.light / 0.35) * if (skin) 0.45 else 1.0
        val bin = (tone.hue / (DEGREES / BINS)).toInt() % BINS
        weight[bin] += w
        east[bin] += w * cos(tone.hue / DEGREES * TAU)
        north[bin] += w * sin(tone.hue / DEGREES * TAU)
    }
    val much = weight.sum() / pixels.size.coerceAtLeast(1)
    if (much < 0.0045) return null
    fun around(bin: Int) = listOf((bin + BINS - 1) % BINS, bin, (bin + 1) % BINS)
    val best = (0 until BINS).maxBy { bin -> around(bin).sumOf { if (it == bin) weight[it] else 0.6 * weight[it] } }
    val hue = (atan2(around(best).sumOf { north[it] }, around(best).sumOf { east[it] }) / TAU * DEGREES + DEGREES) % DEGREES
    return colorOf(0.5, min(0.13, 0.07 + much), hue)
}

/** How a title's own lettering is shown. */
enum class Letters { AsDrawn, Brighter, InPaper }

private fun solid(pixels: IntArray): IntArray {
    val out = IntArray(pixels.size)
    var n = 0
    for (pixel in pixels) if ((pixel ushr 24) > 128) out[n++] = pixel
    return out.copyOf(n)
}

/** Whether lettering of these pixels can be read in the dark, and what has to be done for it; null: there is none. */
internal fun lettersOf(pixels: IntArray): Letters? {
    val ink = solid(pixels)
    if (ink.isEmpty()) return null
    val room = Stage.Room.luminance() + 0.05f
    val contrast = FloatArray(ink.size) { (Color(ink[it] or (0xFF shl 24)).luminance() + 0.05f) / room }.apply { sort() }
    val seen = contrast.count { it >= 3f } / contrast.size.toFloat()
    val chroma = ink.sumOf { toneOf(it).chroma } / ink.size
    return when {
        contrast[contrast.size / 2] >= 4.5f -> Letters.AsDrawn
        seen < 0.25f && chroma < 0.06 -> Letters.InPaper
        // A light word on a dark plate: the plate may stay dark.
        seen >= 0.3f && chroma < 0.3 -> Letters.AsDrawn
        else -> Letters.Brighter
    }
}

/** Whether a drawing is black, white or grey, and see-through where nothing is. */
internal fun isPlain(pixels: IntArray): Boolean {
    val ink = solid(pixels)
    return ink.isNotEmpty() && ink.size < pixels.size * 0.8f && ink.count { toneOf(it).chroma > 0.05 } < ink.size * 0.12f
}

/** How bright a picture is where the words of a page stand: 0 to 1, but for its brightest tenth. */
internal class Brightness(val high: Float) {
    /** Words need a thicker shade over it: soft grey on a picture as bright as this has just enough contrast. */
    val bright: Boolean get() = high >= 0.28f
}

/** Behind the words: the left two fifths, from the menu down to the first row. */
internal fun brightnessOf(width: Int, height: Int, pixels: IntArray): Brightness {
    val light = ArrayList<Float>()
    for (y in height * 2 / 18..height * 9 / 18) for (x in 0..width * 12 / 32) {
        val pixel = Color(pixels[y * width + x])
        light += 0.5f * maxOf(pixel.red, pixel.green, pixel.blue) + 0.5f * (0.2126f * pixel.red + 0.7152f * pixel.green + 0.0722f * pixel.blue)
    }
    light.sort()
    return Brightness(light[(light.size * 9 / 10).coerceAtMost(light.lastIndex)])
}
