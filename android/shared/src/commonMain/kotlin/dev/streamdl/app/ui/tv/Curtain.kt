package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Stage
import kotlin.math.floor

/** Where the window stands while a film is waited for, and how large it is. */
private const val MIDDLE_X = 480f
private const val MIDDLE_Y = 178f
private const val UNIT = 4.2f

/** Before a film the lamp goes on in the window, and breathes; with the first picture the window opens to it. [words]: below. */
@Composable
fun Curtain(waiting: Boolean, words: @Composable () -> Unit) {
    var hangs by remember { mutableStateOf(waiting) }
    var show by remember { mutableStateOf(WindowShow()) }
    val said = remember { Animatable(0f) }
    LaunchedEffect(waiting) {
        if (waiting) {
            show = WindowShow()
            hangs = true
            with(show) { light() }
            said.animateTo(1f, tween(400, delayMillis = 300))
        } else if (hangs) {
            said.animateTo(0f, tween(90))
            show.openUp()
            hangs = false
        }
    }
    if (!hangs) return
    val breath = rememberWaiting()
    val now = show
    val moves = remember(now, breath) {
        SceneMoves({ now.lamp.value * breath.lamp() }, { now.wall.value * breath.lamp() }, { now.floor.value * breath.lamp() }, { now.rim.value * breath.lamp() }, breath.tail, cat = { now.cat.value }, glass = { now.glass.value })
    }
    val opening = remember { Opening() }
    Box(Modifier.fillMaxSize()) {
        // (In a layer of its own: in every frame only this is drawn anew, and nothing beside it.)
        Canvas(Modifier.fillMaxSize().graphicsLayer {}) {
            val middle = Offset(MIDDLE_X.dp.toPx(), MIDDLE_Y.dp.toPx())
            val unit = UNIT.dp.toPx()
            val open = now.open.value
            if (now.glass.value < 1f) with(opening) { draw(middle, unit, 1f + 26f * open * open) } else drawRect(Stage.Room)
            windowScene(middle, unit, moves)
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = said.value }) { words() }
    }
}
