package dev.streamdl.app.ui.tv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.streamdl.app.live.line
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor

// What stands where a picture is missing: a poster as a printer would set it, and a channel's letters. The colour comes
// from the name, so the same title always looks the same.

internal class Ink(top: Long, foot: Long, window: Long, tileFrom: Long, tileTo: Long, letters: Long) {
    val top = Color(top)
    val foot = Color(foot)
    val window = Color(window)
    val tileFrom = Color(tileFrom)
    val tileTo = Color(tileTo)
    val letters = Color(letters)
}

private val Inks = listOf(
    Ink(0xFF35492B, 0xFF0F190A, 0xFF4A643C, 0xFF2D3D25, 0xFF162010, 0xFF9EBC8E),
    Ink(0xFF244C39, 0xFF061B11, 0xFF33674F, 0xFF204030, 0xFF0D2218, 0xFF88C0A3),
    Ink(0xFF174C49, 0xFF011B19, 0xFF216763, 0xFF15403D, 0xFF062220, 0xFF7AC0BB),
    Ink(0xFF184A55, 0xFF021A1F, 0xFF236473, 0xFF163E47, 0xFF072127, 0xFF7ABDCE),
    Ink(0xFF25465D, 0xFF071823, 0xFF34607E, 0xFF203B4E, 0xFF0D1F2B, 0xFF87B8DA),
    Ink(0xFF314262, 0xFF0D1626, 0xFF435B85, 0xFF293852, 0xFF131D2E, 0xFF96B2E3),
    Ink(0xFF3F3E5F, 0xFF141424, 0xFF575580, 0xFF35344F, 0xFF1B1B2C, 0xFFACABDD),
    Ink(0xFF3D434A, 0xFF13161A, 0xFF545C65, 0xFF33393E, 0xFF1A1D21, 0xFFA9B2BD),
)

internal fun inkOf(name: String): Ink {
    var hash = 0x811C9DC5.toInt() xor 44
    for (letter in name) hash = (hash xor letter.code) * 16777619
    return Inks[(hash ushr 8) % Inks.size]
}

/** More do not fit on a poster. */
private const val MOST_LETTERS = 120

/** The lines of a printed name: one word each, a short one with the next; what is long is set in more words a line. */
internal fun printedLines(name: String): List<String> {
    val words = name.trim().take(MOST_LETTERS).uppercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val lines = mutableListOf<String>()
    for (word in words) if (lines.isNotEmpty() && lines.last().length < 4) lines[lines.lastIndex] = "${lines.last()} $word" else lines += word
    while (lines.size > 4) {
        // The two that are shortest together.
        val at = (0 until lines.lastIndex).minBy { lines[it].length + lines[it + 1].length }
        lines[at] = "${lines[at]} ${lines.removeAt(at + 1)}"
    }
    return lines
}

private fun TextMeasurer.line(text: String, size: Float, density: Density, color: Color, weight: Int = 700): TextLayoutResult =
    measure(text, posterFor(text, poster(40, 40, weight).copy(fontSize = size.sp, lineHeight = size.sp, color = color)), density = density, softWrap = false)

/** How high the capitals of the narrow face are, of its size. */
private const val CAPS = 0.7f

/** A poster that says the name: each line as wide as the paper. */
@Composable
internal fun PrintedPoster(name: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val ink = remember(name) { inkOf(name) }
    val lines = remember(name) { printedLines(name) }
    Box(
        modifier.fillMaxSize().drawWithCache {
            if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind { }
            val unit = size.width / 112.dp()
            val paper = Brush.linearGradient(listOf(ink.top, ink.foot), Offset(size.width * 0.37f, 0f), Offset(size.width * 0.63f, size.height))
            val room = size.width - 2 * 7 * unit * density
            val between = 7 * unit * density
            val sizes = lines.map { line -> (40f * room / measurer.line(line, 40f, this, Stage.Paper).size.width).coerceIn(9f, 56f * unit) }
            // Four short words would be higher than the paper.
            val high = sizes.sumOf { (it * CAPS * density).toDouble() }.toFloat()
            val less = ((size.height * 0.88f - between * (lines.size - 1)) / high).coerceIn(0.1f, 1f)
            val set = lines.mapIndexed { i, line -> measurer.line(line, sizes[i] * less, this, Stage.Paper) to sizes[i] * less * CAPS * density }
            onDrawBehind {
                drawRect(paper)
                // All three corners of the window are seen above the name.
                val grid = 2.2f * density * unit
                translate(size.width / 2 - 21f * grid, 4 * density * unit) { scale(grid, grid, Offset.Zero) { drawPath(WindowPath, ink.window, alpha = 0.55f) } }
                var foot = size.height - 11 * unit * density
                for ((line, letters) in set.asReversed()) {
                    drawText(line, topLeft = Offset(7 * unit * density, foot - line.firstBaseline))
                    foot -= letters + between
                }
            }
        },
    )
}

private fun Int.dp() = this * 1f

/** A channel's name as people say it, and what its list adds to it: "UK: BBC One FHD [backup]" is BBC One in HD. */
class ChannelName(val name: String, val quality: String?)

private val Country = Regex("^\\s*[|\\[(]?\\s*[A-Z]{2,3}\\s*[|\\])]?\\s*[:|\\-–]\\s*")
private val Bracketed = Regex("\\s*[\\[(|][^\\])|]*[\\])|]\\s*")
private val Quality = Regex("(?i)(?<![\\p{L}\\d])(8K|4K|UHD|FHD|HD|SD|HEVC|H\\.?265|2160p|1080p|1080i|720p|576p|480p|50 ?fps|60 ?fps|raw)(?![\\p{L}\\d])")

fun channelName(raw: String): ChannelName {
    val found = Quality.findAll(raw).map { it.value.uppercase() }.toList()
    val quality = when {
        found.any { it == "4K" || it == "UHD" || it == "2160P" || it == "8K" } -> "4K"
        found.any { it == "HD" || it == "FHD" || it.startsWith("1080") || it == "720P" } -> "HD"
        else -> null
    }
    val name = raw.replace(Country, "").replace(Bracketed, " ").replace(Quality, " ").replace(Regex("\\s+"), " ").trim(' ', '-', '|', ':', '.')
    return ChannelName(name.ifBlank { raw.trim() }, quality)
}

/** Its number, or the first letters of its words. */
internal fun channelLetters(name: String): String {
    Regex("\\d{1,3}(?!.*\\d)").find(name)?.let { if (name.length - it.value.length < 14) return prefixOf(name.substring(0, it.range.first)) + it.value }
    val words = name.split(Regex("[\\s&+/-]+")).filter { it.isNotEmpty() && it[0].isLetterOrDigit() }
    if (words.isEmpty()) return name.take(1).uppercase()
    // An abbreviation is its own letters: BBC, CNN.
    val first = words[0]
    if (first.length in 2..3 && first.all { it.isUpperCase() }) return first
    return words.take(2).joinToString("") { it.take(1) }.uppercase()
}

/** "Sport 5" is S5, "Channel 5" and "Kan 11" are their number. */
private fun prefixOf(before: String): String {
    val word = before.trim().split(Regex("\\s+")).lastOrNull().orEmpty()
    return if (word.isEmpty() || word.lowercase() in setOf("channel", "kan", "tv", "ch", "kanal", "canal", "keshet", "reshet", "ערוץ", "כאן", "קשת", "רשת")) "" else word.take(1).uppercase()
}

/** Whether it is written with letters that stand in the middle of a line, not on its foot. */
internal fun fromRight(text: String): Boolean = text.any { it.code in 0x590..0x8FF }

/** A channel without a logo: its letters, as large as the tile, cut by its foot. */
@Composable
internal fun ChannelLetters(name: String, lit: () -> Float, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val ink = remember(name) { inkOf(name) }
    val letters = remember(name) { channelLetters(name) }
    Box(
        modifier.fillMaxSize().drawWithCache {
            val paper = Brush.linearGradient(listOf(ink.tileFrom, ink.tileTo), Offset(0f, 0f), Offset(size.width * 0.6f, size.height))
            val centred = fromRight(letters)
            val large = size.height / density * if (centred) 0.66f else if (letters.length > 2) 1f else 1.3f
            fun set(color: Color) = measurer.line(letters, large, this, color, 800)
            val print = set(ink.letters)
            val dark = set(Stage.Ink)
            val at = if (centred) Offset((size.width - print.size.width) / 2, (size.height - print.size.height) / 2)
            else Offset(size.width - print.size.width - 8 * density, size.height - print.size.height * 0.82f)
            onDrawBehind {
                val on = lit().coerceIn(0f, 1f)
                // (Lit, the tile is a hole in front of its lit edge: one surface, no seam.)
                if (on < 1f) drawRect(paper, alpha = 1f - on)
                if (on < 1f) drawText(print, topLeft = at, alpha = 1f - on)
                if (on > 0f) drawText(dark, topLeft = at, alpha = on)
            }
        },
    )
}

/** For a picture without words on it: the paper alone, in the colours of the name. */
@Composable
internal fun PrintedGround(name: String, modifier: Modifier = Modifier) {
    val ink = remember(name) { inkOf(name) }
    Box(modifier.drawWithCache {
        val paper = Brush.linearGradient(listOf(ink.top, ink.tileTo), Offset(0f, 0f), Offset(size.width * 0.7f, size.height))
        val grid = size.height * 0.56f / 43.6f
        onDrawBehind {
            drawRect(paper)
            // The window, with no light in it.
            translate(size.width / 2 - 23f * grid, size.height / 2 - 24f * grid) { scale(grid, grid, Offset.Zero) { drawPath(WindowPath, ink.window, alpha = 0.45f) } }
        }
    })
}
