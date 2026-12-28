package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The app's start on a television: a lamp goes on behind a window, and the window opens to what is on. Once in a process. */
object Start {
    var over by mutableStateOf(false)
        internal set

    /** The first page has its picture, or has none: there is something to open to. */
    var ready by mutableStateOf(false)

    /** How far the page has come up behind the opened window. */
    internal val arrival = Animatable(0f)

    /** The window is open: before, there is nothing to be seen behind it. */
    internal var open by mutableStateOf(false)

    /** Somebody pressed a key: they have seen it. */
    var hurried by mutableStateOf(false)
}

private const val WORD = "StreamDL"
private const val OPENS_MS = 1_000L

/** The most it waits for the first picture; then the page says itself what is wrong. */
private const val PATIENCE_MS = 6_000L
private const val ROW_MS = 300L

/** The window with its cat, lit once and opened once. */
internal class WindowShow {
    val lamp = Animatable(0f)
    val wall = Animatable(0f)
    val floor = Animatable(0f)
    val rim = Animatable(0f)
    val tail = Animatable(0f)
    val open = Animatable(0f)
    val glass = Animatable(1f)
    val cat = Animatable(0f)
    val moves = SceneMoves({ lamp.value }, { wall.value }, { floor.value }, { rim.value }, { tail.value }, cat = { cat.value }, glass = { glass.value })

    /** The lamp catches: a spark, a moment of nothing, then light. */
    fun CoroutineScope.light() {
        launch {
            lamp.animateTo(0.38f, tween(90))
            lamp.animateTo(0.16f, tween(80))
            lamp.animateTo(1f, tween(330, easing = Settles))
        }
        launch { delay(170); wall.animateTo(1f, tween(560, easing = Settles)) }
        launch { delay(260); floor.animateTo(1f, tween(480, easing = Settles)) }
        launch { delay(300); rim.animateTo(1f, tween(420)) }
        launch {
            delay(560)
            tail.animateTo(-2.4f, tween(220))
            tail.animateTo(2.4f, tween(260))
            tail.animateTo(0f, tween(160))
        }
    }

    /** The cat jumps down and the window comes near until it is all there is. */
    suspend fun openUp() = coroutineScope {
        launch { glass.animateTo(0f, tween(110, easing = LinearEasing)) }
        launch { wall.animateTo(0f, tween(230)) }
        launch { floor.animateTo(0f, tween(180)) }
        launch { cat.animateTo(320f, tween(320, easing = Leave)) }
        open.animateTo(1f, tween(520, easing = Opens))
    }
}

@Composable
fun StartScene() {
    if (Start.over) return
    val show = remember { WindowShow() }
    val word = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val scene = launch {
            with(show) { light() }
            launch { delay(380); word.animateTo(1f, tween(480, easing = LinearEasing)) }
        }
        withTimeoutOrNull(OPENS_MS) { snapshotFlow { Start.hurried && Start.ready }.first { it } }
        withTimeoutOrNull(PATIENCE_MS) { snapshotFlow { Start.ready }.first { it } }
        // (A moment more for the row under the picture, if that is all it takes: it would come up behind the open window.)
        if (!Start.hurried) withTimeoutOrNull(ROW_MS) { FirstPictures.row?.join() }
        // (Whoever pressed a key does not wait for the end of it. It must not go on, either, while the window opens.)
        if (Start.hurried) scene.cancelAndJoin() else scene.join()
        word.animateTo(0f, tween(90))
        Start.open = true
        // (Both to their end: with [Start.over] this scene goes, and a page that has not quite arrived would stay so.)
        coroutineScope {
            launch { delay(260); Start.arrival.animateTo(1f, tween(420, easing = Arrive)) }
            show.openUp()
        }
        Start.over = true
    }
    // (It has 16 texts to keep, or each is laid out anew in every frame.)
    val measurer = rememberTextMeasurer(2 * WORD.length)
    val opening = remember { Opening() }
    Canvas(Modifier.fillMaxSize().graphicsLayer {}) {
        val unit = 5.dp.toPx()
        val middle = Offset(261.dp.toPx(), 232.dp.toPx())
        val open = show.open.value
        if (show.glass.value < 1f) with(opening) { draw(middle, unit, 1f + 22f * open * open) } else drawRect(Stage.Room)
        windowScene(middle, unit, show.moves)
        if (word.value > 0f) {
            // One letter after another.
            var x = 421.dp.toPx()
            WORD.forEachIndexed { i, letter ->
                val print = measurer.measure(letter.toString(), WordType)
                val there = (word.value * (WORD.length + 4) - i) / 4
                drawText(print, topLeft = Offset(x, 260.dp.toPx() - print.firstBaseline), alpha = there.coerceIn(0f, 1f))
                x += measurer.measure(WORD.substring(0, i + 1), WordType).size.width - measurer.measure(WORD.substring(0, i), WordType).size.width
            }
        }
    }
}

private val WordType: TextStyle get() = poster(112, 112, 800).copy(color = androidx.compose.ui.graphics.Color(0xFFFFEAD3))
