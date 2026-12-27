package dev.streamdl.app.platform

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionContext
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import kotlin.math.roundToInt

/** For an activity's pages on a weak device: everything there is at its end at once, as with the system's animations switched off. Null: as the system says. */
internal fun ComponentActivity.still(): CompositionContext? =
    if (Platform.current.weak) window.decorView.createLifecycleAwareWindowRecomposer(object : MotionDurationScale { override val scaleFactor = 0f }, lifecycle) else null

/** How wide the pages of a television are drawn, in dp. */
private const val DRAWN_DP = 960

/**
 * Nearly every television is 960 dp wide, whatever its pixels. For one that is not: what an activity has to apply in
 * attachBaseContext, so that its pages get the same picture, larger or smaller. Null: nothing.
 */
internal fun tvScreen(context: Context): Configuration? {
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return null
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
