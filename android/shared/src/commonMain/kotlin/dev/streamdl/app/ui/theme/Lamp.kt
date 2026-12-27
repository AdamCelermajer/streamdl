package dev.streamdl.app.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.streamdl.app.platform.Platform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The light of a television's pages. What the remote is on is lit, and throws a pool of light under itself; nothing else
// is. A weak television draws all of this in every frame, so what can be made once is: the pool is a small picture, and so
// is each page's shade.

/** Lamplight across a surface, from its upper left. [wide]: paler, for what is as wide as half the screen. */
private class Lamplight(private val wide: Boolean) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val angle = 158f / 180f * PI.toFloat()
        val x = sin(angle)
        val y = -cos(angle)
        val half = (abs(size.width * x) + abs(size.height * y)) / 2
        val middle = Offset(size.width / 2, size.height / 2)
        val way = Offset(x * half, y * half)
        return LinearGradientShader(middle - way, middle + way, if (wide) WideTones else Tones, Stops)
    }

    private companion object {
        val Stops = listOf(0f, 0.55f, 1f)
        val Tones = listOf(Color(0xFFF6BB88), Color(0xFFFDE7D0), Color(0xFFF8D8B6))
        val WideTones = listOf(Color(0xFFFBE0C6), Color(0xFFFFF1E0), Color(0xFFFBE8D2))
    }
}

private val Lit: Brush = Lamplight(false)
private val LitWide: Brush = Lamplight(true)
private val WideFrom = 300.dp

fun DrawScope.lamplight(): Brush = if (size.width > WideFrom.toPx()) LitWide else Lit

/** The pool of light: round, drawn once, and stretched to what it lies under. */
private val PoolPicture: ImageBitmap by lazy {
    val picture = ImageBitmap(128, 128)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(picture), Size(128f, 128f)) {
        drawRect(
            Brush.radialGradient(
                0f to Color(0xFFF6B478).copy(alpha = 0.4f), 0.38f to Color(0xFFE0853A).copy(alpha = 0.21f), 0.7f to Color(0xFFA0541E).copy(alpha = 0.08f), 1f to Color(0xFF783C14).copy(alpha = 0f),
                center = Offset(64f, 64f), radius = 64f,
            ),
        )
    }
    picture
}

/** [wider]: by how much of the width at each side; [below]: how far under the lower edge it ends. */
fun DrawScope.pool(strength: Float, wider: Float, height: Dp, below: Dp) {
    if (strength <= 0f) return
    val width = (size.width * (1 + 2 * wider)).roundToInt()
    drawImage(
        PoolPicture, dstOffset = IntOffset((-size.width * wider).roundToInt(), (size.height + below.toPx() - height.toPx()).roundToInt()),
        dstSize = IntSize(width, height.toPx().roundToInt()), alpha = strength.coerceAtMost(1f),
    )
}

/**
 * How lit something is, from 0 to 1. Read it where it is drawn only. [atOnce]: there are words on it, which turn dark in
 * the same frame and must not wait for the light.
 */
@Composable
fun lampOf(on: Boolean, atOnce: Boolean = true): State<Float> {
    val lamp = remember { Animatable(if (on) 1f else 0f) }
    LaunchedEffect(on) {
        if (on) {
            if (atOnce) lamp.snapTo(maxOf(lamp.value, 0.55f))
            lamp.animateTo(1f, spring(0.9f, 700f))
        } else lamp.animateTo(0f, spring(1f, 300f))
    }
    return lamp.asState()
}

/** How far something is pressed in. */
@Composable
fun pressOf(held: Boolean): State<Float> = animateFloatAsState(if (held) 1f else 0f, tween(if (held) 120 else 200))

/** A button, a row, a word of the menu: at rest [idle], and lit where the remote is. */
fun Modifier.lamplit(lamp: State<Float>, idle: Color, corner: Dp): Modifier = drawBehind {
    val round = CornerRadius(corner.toPx().coerceAtMost(size.height / 2))
    val on = lamp.value
    if (on > 0f) {
        val wide = size.width > WideFrom.toPx()
        if (wide) pool(on * 0.5f, 0.03f, 56.dp, 28.dp) else pool(on, 0.1f, 40.dp, (size.height / density / 2).coerceAtMost(22f).dp)
    }
    if (idle.alpha > 0f && on < 1f) drawRoundRect(idle, cornerRadius = round)
    if (on > 0f) drawRoundRect(lamplight(), cornerRadius = round, alpha = on.coerceIn(0f, 1f))
}

/** Around a picture: a lit edge with a hair of dark between, and the pool under it. [named]: there are words right below.
 * [whole]: what is in it is lit as well, so nothing dark goes between. */
fun Modifier.lampEdge(lamp: State<Float>, corner: Dp = 8.dp, named: Boolean = false, whole: () -> Boolean = { false }): Modifier = drawBehind {
    val on = lamp.value
    if (on <= 0f) return@drawBehind
    pool(on * if (named) 0.62f else 1f, 0.07f, 56.dp, 24.dp)
    val line = 2.5.dp.toPx()
    val out = 1.dp.toPx() + line
    // Filled, not stroked: a line that small gets its light from the surface it is the edge of.
    drawRoundRect(lamplight(), Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(corner.toPx() + out), alpha = on.coerceIn(0f, 1f))
    if (whole()) return@drawBehind
    val gap = 1.dp.toPx()
    drawRoundRect(Stage.Room, Offset(-gap, -gap), Size(size.width + 2 * gap, size.height + 2 * gap), CornerRadius(corner.toPx() + gap), alpha = on.coerceIn(0f, 1f))
}

/** A shade that lets a picture end nowhere in particular. Each part goes from one line to another, from solid to clear. */
class Shade(
    /** From the left: solid up to the first, clear from the second. */
    val left: ClosedFloatingPointRange<Float>? = null, val leftMost: Float = 1f,
    /** Besides, a breath of dark from the left edge of the picture, clear from [washTo]. */
    val wash: Float = 0f, val washTo: Float = 1f,
    /** The same from the right. */
    val right: ClosedFloatingPointRange<Float>? = null, val rightMost: Float = 1f,
    /** From below: clear above the first, solid from the second. */
    val bottom: ClosedFloatingPointRange<Float>? = null, val bottomMost: Float = 1f,
    val top: ClosedFloatingPointRange<Float>? = null, val topMost: Float = 0.8f,
    /** Behind the words: middle, radii, and how thick it is there. */
    val words: Words? = null,
) {
    class Words(val x: Float, val y: Float, val across: Float, val down: Float, val most: Float)

    private var picture by mutableStateOf<ImageBitmap?>(null)

    /** It takes too long for the thread that draws: until then there is none. */
    fun make() {
        if (picture == null) picture = Platform.current.mask(WIDTH, HEIGHT, baked())
    }

    fun drawOn(scope: DrawScope, alpha: Float) {
        val picture = picture ?: return
        if (alpha > 0f) scope.drawImage(picture, dstSize = IntSize(scope.size.width.roundToInt(), scope.size.height.roundToInt()), alpha = alpha.coerceAtMost(1f), colorFilter = Tint)
    }

    /** All parts in one, with a little noise before rounding: a television shows the steps of a dark gradient as stripes. */
    private fun baked(): ByteArray {
        val across = FloatArray(WIDTH) { x ->
            val l = left?.let { leftMost * (1 - smooth((x - it.start) / (it.endInclusive - it.start))) } ?: 0f
            val r = right?.let { rightMost * smooth((x - it.start) / (it.endInclusive - it.start)) } ?: 0f
            (1 - l) * (1 - r) * (1 - wash * (1 - smooth((x - 64f) / (washTo - 64f))))
        }
        val down = FloatArray(HEIGHT) { y ->
            val b = bottom?.let { bottomMost * smooth((y - it.start) / (it.endInclusive - it.start)) } ?: 0f
            val t = top?.let { topMost * (1 - smooth((y - it.start) / (it.endInclusive - it.start))) } ?: 0f
            (1 - b) * (1 - t)
        }
        val out = ByteArray(WIDTH * HEIGHT)
        var noise = 0x2545F491
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            var clear = across[x] * down[y]
            words?.let {
                val dx = (x - it.x) / it.across
                val dy = (y - it.y) / it.down
                val far = dx * dx + dy * dy
                if (far < 1f) clear *= 1 - it.most * (1 - smooth(kotlin.math.sqrt(far)))
            }
            noise = noise xor (noise shl 13)
            noise = noise xor (noise ushr 17)
            noise = noise xor (noise shl 5)
            out[y * WIDTH + x] = ((1 - clear) * 255 + (noise and 0xFF) / 255f).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    companion object {
        /** The page in dp; the picture has as many pixels. */
        const val WIDTH = 960
        const val HEIGHT = 540
        private val Tint = ColorFilter.tint(Stage.Room)
        private fun smooth(t: Float): Float = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    }
}
