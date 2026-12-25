package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density

// Short names that share a line (the tabs, a title's actions): with the system's largest text sizes
// they would be cut in the middle of a word.

/** Material's advice for navigation bars: their text grows at most this much. */
const val BAR_TEXT_MOST = 1.3f

/** How large [labels] can be with every one of them whole in [room] dp; the same for all. */
@Composable
fun fittingTextScale(labels: List<String>, style: TextStyle, room: Float): Float {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val wanted = density.fontScale.coerceAtMost(BAR_TEXT_MOST)
    return remember(labels, room, wanted, density, style) {
        val widest = labels.maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false, density = Density(density.density, wanted)).size.width } / density.density
        if (widest <= room) wanted else (wanted * room / widest).coerceAtLeast(0.7f)
    }
}

/** Text in [content] grows with the system's text size up to [most] times. */
@Composable
fun TextScale(most: Float = BAR_TEXT_MOST, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(most)), content = content)
}
