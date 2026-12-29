package dev.streamdl.app.ui.desk

import androidx.compose.animation.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.abs

// What the computer's pages look like: the film brings the colour, and the app has none of its own. A picture ends in the
// page's colour and has no edge, lists have no box around them, and amber says only how far something was watched.

/** The computer's own letters: one family, and its tall narrow cut for titles, as on a film's poster. The desktop app brings them. */
object DeskFonts {
    var text: FontFamily = FontFamily.Default
    var poster: FontFamily = FontFamily.Default
}

/** The colour the page stands on: a dark tone of the film that is shown, or the app's plain one. */
@Stable
internal class Ground {
    private val shown = Animatable(Palette.Ink)
    private var wanted by mutableStateOf(Tone(Palette.Ink))

    /** To be read while something is drawn: it changes for a moment when another film comes. */
    val color: Color get() = shown.value

    fun plain() {
        wanted = Tone(Palette.Ink)
    }

    /** The tone of [picture], the one at the address [source]. */
    fun of(source: Any, picture: Painter) {
        if (source in known) return of(source)
        learn(source, picture)
        wanted = Tone(known.getValue(source))
    }

    /** At once, when the tone of [source] is known from before. */
    fun of(source: Any?) {
        known[source ?: return]?.let { wanted = Tone(it, atOnce = true) }
    }

    @Composable
    fun Follow() = LaunchedEffect(this, wanted) { if (wanted.atOnce) shown.snapTo(wanted.color) else shown.animateTo(wanted.color, tween(COLOR_MS)) }

    private data class Tone(val color: Color, val atOnce: Boolean = false)

    companion object {
        private const val MOST = 300
        private const val COLOR_MS = 180
        private val known = HashMap<Any, Color>()

        /** The tone of a [picture] that will be shown. */
        fun learn(source: Any, picture: Painter) {
            if (known.size > MOST) known.clear()
            if (source !in known) known[source] = toneOf(picture)
        }
    }
}

internal val LocalGround = staticCompositionLocalOf { Ground() }

/** The page's colour, behind this. */
@Composable
internal fun Modifier.onGround(): Modifier {
    val ground = LocalGround.current
    return drawBehind { drawRect(ground.color) }
}

private const val LIGHTNESS = 0.085f

/** The colour one remembers of a picture (strong ones count for more), as dark as a page can be. A picture without colour gives a plain grey. */
private fun toneOf(picture: Painter): Color {
    val width = 48
    val height = 27
    val small = ImageBitmap(width, height)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(small), Size(width.toFloat(), height.toFloat())) { with(picture) { draw(size) } }
    val pixels = small.toPixelMap()
    var red = 0f
    var green = 0f
    var blue = 0f
    var all = 0f
    for (y in 0 until height) for (x in 0 until width) {
        val c = pixels[x, y]
        val weight = (maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue) + 0.024f) * (0.3f + minOf(1f, (c.red + c.green + c.blue) / 1.5f))
        red += c.red * weight
        green += c.green * weight
        blue += c.blue * weight
        all += weight
    }
    if (all <= 0f) return Palette.Ink
    return darkTone(red / all, green / all, blue / all)
}

/** The hue of a colour with its strength held back, at the darkness of a page. */
internal fun darkTone(red: Float, green: Float, blue: Float): Color {
    val most = maxOf(red, green, blue)
    val least = minOf(red, green, blue)
    val span = most - least
    val light = (most + least) / 2
    val strength = if (span == 0f) 0f else span / (1 - abs(2 * light - 1))
    val hue = when {
        span == 0f -> 0f
        most == red -> (((green - blue) / span) + 6) % 6
        most == green -> (blue - red) / span + 2
        else -> (red - green) / span + 4
    } * 60
    return Color.hsl(hue, if (strength < 0.06f) 0f else (strength * 1.15f).coerceAtMost(0.42f), LIGHTNESS)
}

/** Where a picture ends in the page's colour. */
internal enum class Fade {
    /** On the page of a title: at the right, where the list is, and below, where its text is. */
    Title,

    /** At the top of Home: at the left and below. */
    Hero,

    /** At the top of a column at the right: at the left and below. */
    Column;

    internal fun brushes(ground: Color, size: Size, bar: Float): List<Brush> {
        val none = ground.copy(alpha = 0f)
        fun across(vararg stops: Pair<Float, Color>) = Brush.horizontalGradient(*stops, endX = size.width)
        fun down(vararg stops: Pair<Float, Color>) = Brush.verticalGradient(*stops, endY = size.height)
        val top = Brush.verticalGradient(0f to ground.copy(alpha = 0.6f), 1f to none, endY = bar)
        return when (this) {
            Title -> listOf(
                across(0f to none, 0.52f to none, 0.98f to ground), down(0f to none, 0.3f to none, 0.92f to ground),
                Brush.linearGradient(0f to ground.copy(alpha = 0.88f), 0.56f to none, start = Offset(0f, size.height), end = Offset(size.width, size.height * 0.72f)), top,
            )
            Hero -> listOf(across(0f to ground, 0.48f to none), down(0f to none, 0.4f to none, 0.86f to ground), top)
            Column -> listOf(across(0f to ground, 0.3f to none), down(0f to none, 0.45f to none, 0.98f to ground), top)
        }
    }
}

/** The picture of a film, without an edge ([fade]); until it is there, the same one as it was shown elsewhere. [tones]: the page takes its colour from it. */
@Composable
internal fun FilmArt(source: String?, fade: Fade, alignment: Alignment, modifier: Modifier = Modifier, tones: Boolean = true, onFailed: () -> Unit = {}) {
    val ground = LocalGround.current
    val context = LocalPlatformContext.current
    val picture = remember(source) { ImageRequest.Builder(context).data(imageModel(source)).placeholderMemoryCacheKey(source).build() }
    LaunchedEffect(source, tones) { if (tones) ground.of(source) }
    Box(
        modifier.drawWithCache {
            val brushes = fade.brushes(ground.color, size, 150.dp.toPx())
            onDrawWithContent {
                drawContent()
                brushes.forEach { drawRect(it) }
            }
        },
    ) {
        if (!source.isNullOrBlank()) AsyncImage(
            picture, contentDescription = null, contentScale = ContentScale.Crop, alignment = alignment, modifier = Modifier.fillMaxSize(),
            onSuccess = { if (tones) ground.of(source, it.painter) }, onError = { onFailed() },
        )
    }
}

/** How far something was watched ([color] amber), or is downloaded (then white): a thin line. A title only just started still shows a sliver. */
@Composable
internal fun TimeLine(part: () -> Float, modifier: Modifier = Modifier, color: Color = Palette.Lamp, height: Dp = 4.dp) {
    Box(
        modifier.fillMaxWidth().height(height).drawBehind {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(Palette.Text.copy(alpha = 0.22f), cornerRadius = round)
            val at = part().coerceIn(0f, 1f)
            if (at > 0f) drawRoundRect(color, size = Size(size.width * at.coerceAtLeast(0.03f), size.height), cornerRadius = round)
        },
    )
}

/** One part of the credits: [link] is a small word between ("directed by"), else a name, which can be clicked. */
internal class Credit(val text: String, val link: Boolean = false, val onClick: (() -> Unit)? = null)

/** Who made a film, set as at the foot of its poster: tall narrow names with small words between them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Credits(credits: List<Credit>, modifier: Modifier = Modifier, small: Boolean = false, lines: Int = 2) {
    if (credits.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(CreditGap), maxLines = lines, itemVerticalAlignment = Alignment.CenterVertically) {
        credits.forEachIndexed { i, credit ->
            val before = credits.getOrNull(i - 1)?.takeIf { it.link }
            when {
                // A small word is never the last one of a line: it goes along with the name after it.
                credit.link -> if (credits.getOrNull(i + 1)?.link != false) CreditText(credit, small, Modifier.alignByBaseline())
                before == null -> CreditText(credit, small, Modifier.alignByBaseline())
                else -> Row(Modifier.alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(CreditGap)) {
                    CreditText(before, small, Modifier.alignByBaseline())
                    CreditText(credit, small, Modifier.alignByBaseline())
                }
            }
        }
    }
}

@Composable
private fun CreditText(credit: Credit, small: Boolean, modifier: Modifier) =
    if (credit.link) Text(credit.text, style = CreditLink, color = Palette.TextDim, maxLines = 1, modifier = modifier)
    else Text(
        credit.text.uppercase(), style = if (small) CreditName.copy(fontSize = 28.sp, lineHeight = 32.sp) else CreditName, color = Palette.Text.copy(alpha = 0.72f), maxLines = 1,
        modifier = modifier.then(credit.onClick?.let { Modifier.press(4.dp, onClick = it) } ?: Modifier),
    )

private val CreditGap = 13.dp
private val CreditName get() = TextStyle(
    fontFamily = DeskFonts.poster, fontSize = 34.sp, lineHeight = 36.sp, letterSpacing = 0.012.em, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)
private val CreditLink get() = TextStyle(fontFamily = DeskFonts.poster, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 20.sp, letterSpacing = 0.02.em)
