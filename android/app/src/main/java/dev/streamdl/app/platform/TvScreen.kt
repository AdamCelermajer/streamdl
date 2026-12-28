package dev.streamdl.app.platform

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionContext
import dev.streamdl.app.BuildConfig
import kotlin.math.roundToInt

/** Everything moves on every device, as the system says. (Still named by the player's page; it goes with that.) */
@Suppress("UnusedReceiverParameter")
internal fun ComponentActivity.still(): CompositionContext? = null

/** How wide the pages of a television are drawn, in dp. */
private const val DRAWN_DP = 960

/**
 * Nearly every television is 960 dp wide, whatever its pixels. For one that is not: what an activity has to apply in
 * attachBaseContext, so that its pages get the same picture, larger or smaller. Null: nothing.
 */
internal fun tvScreen(context: Context): Configuration? {
    if (!BuildConfig.TV) return null
    val now = context.resources.configuration
    val wide = maxOf(now.screenWidthDp, now.screenHeightDp)
    if (wide == Configuration.SCREEN_WIDTH_DP_UNDEFINED || wide in DRAWN_DP - 10..DRAWN_DP + 10) return null
    fun scaled(dp: Int) = (dp * DRAWN_DP / wide.toFloat()).roundToInt()
    return Configuration().apply {
        // (Zero: the one of the system stays.)
        fontScale = 0f
        densityDpi = (now.densityDpi * wide / DRAWN_DP.toFloat()).roundToInt()
        screenWidthDp = scaled(now.screenWidthDp)
        screenHeightDp = scaled(now.screenHeightDp)
        smallestScreenWidthDp = scaled(now.smallestScreenWidthDp)
    }
}
