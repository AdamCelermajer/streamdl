package dev.streamdl.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import dev.streamdl.app.ui.theme.Palette

/** In place of a large picture that is not there: the app's cat before its screen, turned down low. */
@Composable
fun NoPicture(modifier: Modifier = Modifier) {
    val screen = remember { PathParser().parsePathString(SCREEN).toPath() }
    val cat = remember { PathParser().parsePathString(CAT).toPath() }
    Canvas(modifier) {
        val scale = size.minDimension * 0.42f / HEIGHT
        val glow = size.minDimension * 0.6f
        drawRect(Brush.radialGradient(listOf(Palette.Amber.copy(alpha = 0.10f), Color.Transparent), center = center, radius = glow))
        withTransform({
            translate(center.x - WIDTH * scale / 2, center.y - HEIGHT * scale / 2)
            scale(scale, scale, pivot = Offset.Zero)
        }) {
            drawPath(screen, Palette.Amber.copy(alpha = 0.32f))
            drawPath(cat, Palette.Ink)
        }
    }
}

// The one-colour launcher icon as outlines.
private const val WIDTH = 72.4f
private const val HEIGHT = 100f
private const val SCREEN = "M10.2 2.3L12.4 2L14.7 2L17.1 2.6L18.4 3.2L63.1 28.9L65.3 30.4L67.4 32.7L68.8 35.9L69.2 39.2L68.8 41.9L68.3 43.3L67 45.6" +
    "L64.5 48L50.7 56L50.3 55.8L49.4 43.8L49 42.4L48.4 41.3L47.5 40.5L45.6 40L43.8 40.4L39.6 42.5L38.2 42.7L35 42.5" +
    "L33.6 42.1L32.7 41.5L30.4 38.7L29 37.7L26.7 37.6L25.4 38.2L24 40.1L22 44.7L19.6 51.6L18.8 54.8L18.7 58.5L19.7 63.6" +
    "L19.5 65.4L13.8 75.5L13.4 75.9L11.5 75.8L8.3 74.8L5.5 72.9L3.5 70.5L2.2 67.3L2 65L2 11.5L2.6 9.2L4.5 6L7.4 3.5Z"
private const val CAT = "M27.1 39.2L27.6 38.8L31.2 43.8L32.7 45.3L34.1 45L36.4 44.9L40.1 45.6L45.2 42.2L46.5 41.7L46.8 41.9L47.1 44.7L47.3 51.6" +
    "L47.8 56.2L47.2 60.4L45.5 64.1L45.5 64.5L49.9 71.4L53.1 78.3L54.6 83.9L55 87.6L54.6 91.2L54.8 91.7L57.1 91.4L59.9 90.4" +
    "L61.9 88.5L62.4 86.6L62.4 84.3L61.8 82.5L57.9 76.5L56.9 74.2L56.6 71.4L57.5 68.2L58.5 66.8L60.4 65.3L63.1 64.4" +
    "L64.5 64.3L66.4 64.4L68.7 65.1L69.7 66.4L69.7 67.7L69.1 68.6L68.2 69.3L67.3 69.4L65 69L63.1 69.4L62.2 70.2L61.8 71.4" +
    "L62.1 73.3L65.6 78.3L66.9 80.6L67.4 82L67.9 85.3L67.9 87.6L66.9 90.8L65 93.4L62.2 95.5L58.5 96.9L56.2 97.4L53 97.5" +
    "L47.9 97.3L30 97.5L19.8 97.3L17.1 96.9L14.7 95.6L13.2 93.5L12.7 92.2L12.4 89.4L12.8 85.3L14.1 80.6L16 76.5L20.4 69.1" +
    "L22.9 64.5L21.5 60.4L21 57.6L21.1 55.8L21.6 53.5L23.8 47Z"
