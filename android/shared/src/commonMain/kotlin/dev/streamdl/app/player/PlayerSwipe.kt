package dev.streamdl.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.streamdl.app.live.clockText
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.LightMode
import dev.streamdl.app.ui.icons.VolumeUp
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.sign

/** What a finger that slides over the video changes. */
sealed interface Swipe {
    /** The place in the video, taken when the finger is lifted. */
    data class Seek(val toMs: Long, val byMs: Long, val durationMs: Long) : Swipe

    /** 0..1 */
    data class Brightness(val level: Float) : Swipe

    /** 0..1 */
    data class Volume(val level: Float) : Swipe
}

/** How things are when the finger touches the video. */
class SwipeStart(
    val positionMs: Long,
    /** 0: there is nothing to seek in (live, or not loaded yet). */
    val durationMs: Long,
    val brightness: Float,
    /** Null: the volume cannot be set. Then the right half changes the brightness too. */
    val volume: Float?,
)

/**
 * One slide of a finger over the video, from ([x], [y]) in a view of [width] x [height] pixels:
 * left and right for the time, up and down for the brightness (left half) and the volume (right
 * half). The first movement decides which, and it stays that until the finger is lifted.
 */
class PlayerSwipe(private val x: Float, y: Float, private val width: Float, private val height: Float, density: Float, private val start: SwipeStart) {
    private enum class Axis { ACROSS, UP }

    /** From the edges the system's own gestures come (back, status bar, home). */
    private val atTheEdge = (EDGE_DP * density).let { edge -> x < edge || y < edge || x > width - edge || y > height - edge }
    private var axis: Axis? = null
    private var fromX = 0f
    private var fromY = 0f

    /** The finger is now ([dx], [dy]) away from where it began. Null: that changes nothing. */
    fun move(dx: Float, dy: Float): Swipe? {
        if (atTheEdge || width <= 0 || height <= 0) return null
        val axis = axis ?: (if (abs(dx) > abs(dy)) Axis.ACROSS else Axis.UP).also {
            axis = it
            // What it took to tell a slide from a tap does not count.
            fromX = dx
            fromY = dy
        }
        if (axis == Axis.ACROSS) {
            if (start.durationMs <= 0) return null
            val to = (start.positionMs + seekBy((dx - fromX) / width, start.durationMs)).coerceIn(0, start.durationMs)
            return Swipe.Seek(to, to - start.positionMs, start.durationMs)
        }
        val by = (fromY - dy) / (height * FULL_RANGE)
        val volume = start.volume?.takeIf { x > width / 2 } ?: return Swipe.Brightness((start.brightness + by).coerceIn(0f, 1f))
        return Swipe.Volume((volume + by).coerceIn(0f, 1f))
    }

    private companion object {
        const val EDGE_DP = 24f

        /** The part of the height that goes from dark to bright. */
        const val FULL_RANGE = 0.7f

        const val NEAR_MS = 60_000f
        const val FAR_MS = 600_000f

        /**
         * [part] of the width, in ms: a short slide is exact (some seconds), a long one goes far (10
         * minutes across the whole screen). Less in a short video.
         */
        fun seekBy(part: Float, durationMs: Long): Long {
            val most = minOf(FAR_MS, durationMs * 0.5f)
            val near = minOf(NEAR_MS, most)
            val p = abs(part).coerceAtMost(1f)
            return (part.sign * (near * p + (most - near) * p * p * p)).toLong()
        }
    }
}

/** A slide shorter than this was not meant to go anywhere. */
const val MIN_SEEK_MS = 1_000L

/** What the finger changes right now, near the top of the video; it fades when the finger is lifted ([swipe] is null). */
@Composable
fun SwipeHint(swipe: Swipe?, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(swipe) }
    if (swipe != null) last = swipe
    AnimatedVisibility(swipe != null, modifier, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier.background(Color.Black.copy(alpha = 0.65f), CircleShape).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (val shown = last) {
                is Swipe.Seek -> {
                    Text(clockText(shown.toMs), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    LevelBar(if (shown.durationMs > 0) shown.toMs.toFloat() / shown.durationMs else 0f)
                    Text((if (shown.byMs < 0) "\u2212" else "+") + clockText(abs(shown.byMs)), color = Palette.Amber, style = MaterialTheme.typography.titleMedium)
                }
                is Swipe.Brightness -> {
                    Icon(Icons.Rounded.LightMode, contentDescription = "Brightness", tint = Color.White, modifier = Modifier.size(24.dp))
                    LevelBar(shown.level)
                }
                is Swipe.Volume -> {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Volume", tint = Color.White, modifier = Modifier.size(24.dp))
                    LevelBar(shown.level)
                }
                null -> {}
            }
        }
    }
}

@Composable
private fun LevelBar(level: Float) = LinearProgressIndicator(
    progress = { level }, color = Palette.Amber, trackColor = Color.White.copy(alpha = 0.25f), drawStopIndicator = {},
    modifier = Modifier.width(140.dp).height(4.dp),
)
