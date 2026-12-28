package dev.streamdl.app.ui.common

import dev.streamdl.app.ui.desk.posterWidth
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.Start
import kotlin.coroutines.coroutineContext

// Quiet shapes, as high as what takes their place: nothing on the page moves when it comes.

/** The light of the shapes, coming and going slowly, for [pulse]; all shapes of a page share one. Still when not [moving]. */
@Composable
fun rememberPulse(moving: Boolean = true): State<Float> {
    val light = remember { Animatable(1f) }
    LaunchedEffect(moving) {
        // With animations switched off on the device the shapes stay as they are.
        if (!moving || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        light.snapTo(1f)
        light.animateTo(0.5f, infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse))
    }
    return light.asState()
}

/** Only the layer changes: nothing is composed or laid out again. */
fun Modifier.pulse(light: State<Float>): Modifier = graphicsLayer {
    alpha = light.value
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

/** What a screen reader says of the shapes. */
fun Modifier.loading(): Modifier = semantics { contentDescription = "Loading" }

/** Where a picture or a button will be. */
@Composable
fun Blank(modifier: Modifier) = Box(modifier.background(Palette.Slate, MaterialTheme.shapes.small))

/** Where a line of text in [style] will be, [width] wide. */
@Composable
fun BlankLine(style: TextStyle, width: Dp, modifier: Modifier = Modifier) {
    val height = with(LocalDensity.current) { style.lineHeight.toDp() }
    Box(modifier.height(height), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.width(width).height(height * 0.6f).background(Palette.Slate, MaterialTheme.shapes.extraSmall))
    }
}

/** A row of posters with its heading, as [SectionLabel] and [PosterCard] draw them. */
@Composable
fun BlankPosterRow() {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.padding(start = PageSide, top = 18.dp, bottom = 8.dp).height(48.dp), contentAlignment = Alignment.CenterStart) {
            BlankLine(MaterialTheme.typography.titleMedium, 150.dp)
        }
        // Cut off at the edge of the page, as the row is.
        Row(Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start, unbounded = true).padding(horizontal = PageSide), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val poster = posterWidth()
            repeat((windowDp().width / (poster.value.toInt() + 10) + 1).coerceAtMost(12)) { Column(Modifier.width(poster)) { BlankPoster() } }
        }
    }
}

/** A poster with its name and year. */
@Composable
fun BlankPoster() {
    Blank(Modifier.fillMaxWidth().aspectRatio(2f / 3f))
    BlankLine(MaterialTheme.typography.bodySmall, 84.dp, Modifier.padding(top = 6.dp))
    BlankLine(MaterialTheme.typography.labelSmall, 34.dp, Modifier.padding(top = 1.dp))
}
