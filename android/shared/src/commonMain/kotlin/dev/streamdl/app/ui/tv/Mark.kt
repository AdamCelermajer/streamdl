package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.streamdl.app.ui.theme.Stage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import okio.Path.Companion.toPath

// The app's sign, drawn: a window that is a play button, lit from inside, and the cat that sits before it. All of it is
// on the grid of docs/icon (48 units), so the small mark and the scene are the same drawing.

private fun path(data: String): Path = PathParser().parsePathString(data).toPath()

/** The window alone. */
internal val WindowPath: Path get() = Drawing.window

private object Drawing {
    val window = path("M5.4 8.8A6.6 6.6 0 0 1 15.29 3.08L41.69 18.28A6.6 6.6 0 0 1 41.69 29.72L15.29 44.92A6.6 6.6 0 0 1 5.4 39.2Z")
    private const val HEAD = "C32.6 34.2 32.9 32.8 32.55 31.4C32.3 30.4 32.12 29.7 32.06 28.9L31.86 24.95C31.8 24.15 31.1 23.9 30.45 24.4L27.35 26.85C26.2 26.6 25 26.55 23.85 26.7L20.85 22.7C20.35 22.05 19.65 22.15 19.4 22.95L17.75 28.6C16.75 30.3 16.35 32.4 16.45 34.4C16.5 35.8 16.75 37.1 17.15 38.2"
    /** Head and shoulders, as far as the window goes. */
    val head = path("M31.8 35.41${HEAD}C15.5 40.3 14 42.7 13.3 45.67L15.29 44.92L31.8 35.41Z")
    val cat = path("M31.8 35.41${HEAD}C14.2 42 11.7 47 11.5 52.4C11.42 54.4 11.3 55.6 11.4 56.8C11.5 58 12.3 58.6 13.6 58.6H34.6C36 58.6 36.7 57.9 36.7 56.7C36.7 55.5 36.65 54 36.5 52.2C36.1 47 34.4 42.2 31.5 38.3C31.45 37.3 31.5 36.3 31.8 35.41Z")
    val tail = path("M33.5 56.7C39.5 57.8 43.9 56.2 43.1 50.9C42.6 47.4 38.9 46 39.3 43C39.6 40.8 41.8 39.9 43.8 40.7")
    /** Its back, for where there is no lamp to light its edge. */
    val back = path("M36.45 57L36.25 52.2C35.85 47 34.15 42.4 31.5 38.8")
    val whiskers = path("M18.6 34.7C16.4 34.1 14 34 11.4 34.4M18.7 36C16.6 36.1 14.4 36.7 12.2 37.8M30.6 34.7C32.8 34.1 35.2 34 37.8 34.4M30.5 36C32.6 36.1 34.8 36.7 37 37.8")

    val lamp = Brush.linearGradient(0f to Color(0xFFF4B27C), 0.55f to Color(0xFFFDE7D0), 1f to Color(0xFFF6D3AE), start = Offset(8f, 4f), end = Offset(28f, 42f))
    val rim = Brush.verticalGradient(0f to Color(0x33F7B777), 0.25f to Color(0xE6F0A05A), 0.6f to Color(0x8CD97B32), 1f to Color(0x00B5601F), startY = 37.5f, endY = 57f)
    val unlit = Brush.linearGradient(0f to Color(0xFF3A332D), 0.55f to Color(0xFF2E2824), 1f to Color(0xFF241F1C), start = Offset(8f, 4f), end = Offset(28f, 42f))

    val dusk = Color(0xFF4A423B)

    /** Behind the glass the lamp itself. */
    val heart = Brush.radialGradient(0f to Color(0xF2FFF6E8), 0.5f to Color(0x73FFEBD3), 1f to Color(0x00FFE0BC), center = Offset(21f, 25f), radius = 26f)

    /** Pixels for a unit, in what is made once. */
    private const val FINE = 2f
    const val WALL_ACROSS = 86f
    const val WALL_DOWN = 66f

    /** Light on the wall behind the window, and close around the glass a bright edge: that is what makes it look lit. Made once, small, and stretched. */
    val wall: ImageBitmap by lazy {
        val wide = WALL_ACROSS * 2 * FINE
        val high = WALL_DOWN * 2 * FINE
        val picture = ImageBitmap(wide.roundToInt(), high.roundToInt())
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(picture), Size(wide, high)) {
            scale(1f, high / wide, Offset.Zero) {
                drawRect(
                    Brush.radialGradient(0f to Color(0x85E0853A), 0.28f to Color(0x47B5601F), 0.58f to Color(0x1A6B3410), 1f to Color(0x002A1306), center = Offset(wide / 2, wide / 2), radius = wide / 2),
                    size = Size(wide, wide),
                )
            }
            translate((WALL_ACROSS - 20f) * FINE, (WALL_DOWN - 24f) * FINE) {
                scale(FINE, FINE, Offset.Zero) {
                    repeat(14) { i -> drawPath(window, Color(0xFFF6B478), alpha = 0.072f - 0.05f * i / 13, style = Stroke(0.42f * (i + 1), join = StrokeJoin.Round)) }
                }
            }
        }
        picture
    }
    val glow: ImageBitmap by lazy { round(0f to Color(0x80E0853A), 0.4f to Color(0x3DA9571C), 0.75f to Color(0x125E2D0E), 1f to Color(0x002A1306)) }
    val floor: ImageBitmap by lazy { round(0f to Color(0x9EF6B478), 0.35f to Color(0x52D07A33), 0.7f to Color(0x1A7A3D12), 1f to Color(0x003A1B08)) }

    private fun round(vararg stops: Pair<Float, Color>): ImageBitmap {
        val side = 240
        val picture = ImageBitmap(side, side)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(picture), Size(side.toFloat(), side.toFloat())) {
            drawRect(Brush.radialGradient(*stops, center = Offset(side / 2f, side / 2f), radius = side / 2f))
        }
        return picture
    }
}

private fun DrawScope.light(picture: ImageBitmap, middle: Offset, across: Float, down: Float, alpha: Float, half: Boolean = false) {
    if (alpha <= 0f) return
    drawImage(
        picture, srcOffset = if (half) IntOffset(0, picture.height / 2) else IntOffset.Zero, srcSize = if (half) IntSize(picture.width, picture.height / 2) else IntSize(picture.width, picture.height),
        dstOffset = IntOffset((middle.x - across).roundToInt(), (if (half) middle.y else middle.y - down).roundToInt()),
        dstSize = IntSize((across * 2).roundToInt(), (if (half) down else down * 2).roundToInt()), alpha = alpha.coerceAtMost(1f),
    )
}

/** The small mark, for the menu. The cat is dark and not a hole: there is a picture behind it. */
@Composable
fun Mark(size: Dp, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) {
    scale(this.size.width / 48f, pivot = Offset.Zero) {
        drawPath(Drawing.window, Drawing.lamp)
        drawPath(Drawing.head, Stage.Room)
    }
}

/** The light around a window that stands large on a page. */
internal fun DrawScope.windowLight(middle: Offset, across: Float, down: Float) = light(Drawing.glow, middle, across, down, 1f)

/** The pane alone, [unit] pixels for one of its 48 units. */
internal fun DrawScope.windowPane(unit: Float) = scale(unit, unit, Offset.Zero) { drawPath(Drawing.window, Drawing.lamp, alpha = 0.9f) }

/** What moves in the scene, each from 0 to 1 but for the angles. Read while drawing only. */
class SceneMoves(
    val lamp: () -> Float = { 1f }, val wall: () -> Float = lamp, val floor: () -> Float = wall, val rim: () -> Float = lamp,
    val tail: () -> Float = { 0f }, val ear: () -> Float = { 0f },
    /** How far the cat has gone down, in dp. */
    val cat: () -> Float = { 0f },
    /** The glass itself: gone where the window is a way through. */
    val glass: () -> Float = { 1f },
)

/** The whole sign: the light on the wall, the window, the cat before it, its light on the floor. [middle]: of the window; [unit]: one of the grid's 48. */
fun DrawScope.windowScene(middle: Offset, unit: Float, moves: SceneMoves, lit: Boolean = true) {
    val corner = Offset(middle.x - 20f * unit, middle.y - 24f * unit)
    val ground = corner.y + 58.4f * unit
    val lamp = moves.lamp()
    if (lit) {
        light(Drawing.wall, middle, Drawing.WALL_ACROSS * unit, Drawing.WALL_DOWN * unit, moves.wall())
        light(Drawing.floor, Offset(middle.x + 2 * unit, ground), 70f * unit, 12.4f * unit, moves.floor(), half = true)
    } else drawRect(Brush.horizontalGradient(0f to Color(0x1AF7F0E6), 0.6f to Color(0x1AF7F0E6), 1f to Color(0x00F7F0E6), endX = middle.x + 56f * unit), Offset(0f, ground + 0.2f * unit), Size(middle.x + 56f * unit, density))
    withTransform({
        translate(corner.x, corner.y)
        scale(unit, unit, Offset.Zero)
    }) {
        val glass = moves.glass()
        if (glass > 0f) {
            if (lamp < 1f || !lit) drawPath(Drawing.window, Drawing.unlit, alpha = glass)
            if (lit) {
                drawPath(Drawing.window, Drawing.lamp, alpha = glass * lamp)
                drawPath(Drawing.window, Drawing.heart, alpha = glass * lamp)
            }
        }
        translate(0f, moves.cat() * density / unit) {
            val rim = if (lit) moves.rim() else 0f
            rotate(moves.tail(), Offset(33.5f, 56.7f)) {
                if (rim > 0f) drawPath(Drawing.tail, Drawing.rim, alpha = rim, style = Stroke(3.3f, cap = StrokeCap.Round))
                if (!lit) drawPath(Drawing.tail, Drawing.dusk, style = Stroke(3.2f, cap = StrokeCap.Round))
                translate(0.42f, 0.16f) { drawPath(Drawing.tail, Stage.Room, style = Stroke(3.1f, cap = StrokeCap.Round)) }
            }
            if (rim > 0f) translate(0.28f, 0f) { drawPath(Drawing.cat, Drawing.rim, alpha = rim) }
            if (rim > 0f) translate(-0.28f, 0f) { drawPath(Drawing.cat, Drawing.rim, alpha = rim * 0.7f) }
            drawPath(Drawing.cat, Stage.Room)
            if (!lit) drawPath(Drawing.back, Drawing.dusk, style = Stroke(0.5f, cap = StrokeCap.Round))
            if (rim > 0f) drawPath(Drawing.whiskers, Color(0xFF3B2412), alpha = rim * 0.75f, style = Stroke(0.28f, cap = StrokeCap.Round))
        }
    }
}

/** The room with a hole in it as the window is, [open] times as large as the glass: what is behind it is seen through it. */
internal class Opening {
    private val cover = Path()
    private val hole = Path()
    private val place = Matrix()

    fun DrawScope.draw(middle: Offset, unit: Float, open: Float) {
        place.reset()
        place.translate(middle.x, middle.y)
        place.scale(unit * open, unit * open)
        place.translate(-20f, -24f)
        hole.rewind()
        hole.addPath(Drawing.window)
        hole.transform(place)
        cover.rewind()
        cover.fillType = PathFillType.EvenOdd
        cover.addRect(Rect(0f, 0f, size.width, size.height))
        cover.addPath(hole)
        drawPath(cover, Stage.Room)
    }
}

/** While something is waited for the light breathes; now and then the cat's tail moves. */
@Composable
fun rememberWaiting(): SceneMoves {
    val time = rememberInfiniteTransition()
    val breath = time.animateFloat(0f, 1f, infiniteRepeatable(tween(1_600, easing = LinearEasing), RepeatMode.Restart))
    val sway = time.animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing), RepeatMode.Restart))
    return remember(breath, sway) {
        val lamp = { 0.76f + 0.24f * cos(breath.value * 2 * PI.toFloat()) }
        SceneMoves(lamp, tail = { sway.value.let { if (it < 0.35f) 3f * kotlin.math.sin(it / 0.35f * 2 * PI.toFloat()) else 0f } })
    }
}

internal val Opens: Easing = CubicBezierEasing(0.55f, 0f, 0.25f, 1f)
internal val Settles: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)

@Composable
internal fun rememberMove(from: Float = 0f) = remember { Animatable(from) }
