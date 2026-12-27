package dev.streamdl.app.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt

/**
 * How large everything is drawn: as the pages were drawn for a window of [WIDTH] x [HEIGHT], and larger or smaller with the window, so
 * that a large screen shows the same page larger and not a small page with much room around it. Ctrl (Cmd) with + and - changes it on top of that.
 */
internal object PageSize {
    private const val WIDTH = 1880f
    private const val HEIGHT = 1030f
    private const val MOST = 2.5f

    /** In a small window more has to fit in. */
    private const val LEAST = 0.86f

    /** In percent, as in a browser. */
    private val STEPS = listOf(70, 80, 90, 100, 110, 125, 150, 175, 200)
    private const val USUAL = 100
    private const val CHOSEN = "size"

    private val settings by lazy { FileSettings.of("window") }
    private var chosen by mutableIntStateOf(settings.getString(CHOSEN)?.toIntOrNull()?.takeIf { it in STEPS } ?: USUAL)

    fun larger() = choose(STEPS.firstOrNull { it > chosen })
    fun smaller() = choose(STEPS.lastOrNull { it < chosen })
    fun usual() = choose(USUAL)

    private fun choose(size: Int?) {
        chosen = size ?: return
        settings.putString(CHOSEN, size.takeIf { it != USUAL }?.toString())
    }

    /** How much larger than usual in a window of [width] x [height] dp. (In steps: the pages are not laid out anew for each point of a window that is drawn larger.) */
    fun grown(width: Float, height: Float): Float = ((minOf(width / WIDTH, height / HEIGHT)).coerceIn(LEAST, MOST) * 50).roundToInt() / 50f

    @Composable
    fun density(): Density {
        val screen = LocalDensity.current
        val window = LocalWindowInfo.current.containerSize
        val larger = grown(window.width / screen.density, window.height / screen.density) * chosen / 100
        return Density(screen.density * larger, screen.fontScale)
    }
}
