package dev.streamdl.app.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Resources
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The brightness of the screen while [activity] shows, and the volume of videos, both 0..1. The
 * brightness is the window's own: the system's setting stays, and is back when the player closes.
 */
internal class ScreenAndSound(private val activity: Activity) {
    private val audio = activity.getSystemService(AudioManager::class.java)

    /** What was chosen in this player; null: the system's. */
    var chosen: Float? = null
        private set

    /** As the eye sees it: the lower half of the range is not all but black. */
    var brightness: Float
        get() = chosen ?: systemBrightness().pow(1 / GAMMA)
        set(value) {
            chosen = value.coerceIn(0f, 1f)
            show(chosen)
        }

    /** The small window lies over other apps: the brightness there is the system's. */
    fun small(small: Boolean) = show(chosen.takeUnless { small })

    private fun show(level: Float?) {
        activity.window.attributes = activity.window.attributes.apply {
            // (0 would turn the light off on some devices.)
            screenBrightness = level?.pow(GAMMA)?.coerceAtLeast(DARKEST) ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** (Some makers count further than 255.) */
    @SuppressLint("DiscouragedApi")
    private fun systemBrightness(): Float {
        val most = runCatching {
            Resources.getSystem().run { getInteger(getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")) }
        }.getOrNull()?.takeIf { it > 0 } ?: 255
        val now = runCatching { Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull() ?: return 0.5f
        return (now.toFloat() / most).coerceIn(0f, 1f)
    }

    /** Null: the volume is not the app's to set (a device with a fixed one). */
    val volume: Float?
        get() = if (audio == null || audio.isVolumeFixed) null else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / steps

    private val steps get() = (audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0).coerceAtLeast(1)

    fun setVolume(level: Float) {
        val step = (level * steps).roundToInt()
        // ("Do not disturb" can forbid it.)
        runCatching { if (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) != step) audio?.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }

    private companion object {
        const val GAMMA = 2.2f
        const val DARKEST = 0.005f
    }
}
