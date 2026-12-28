package dev.streamdl.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.theme.Palette

/**
 * "Skip intro": where the opening titles are is read from the chapters of the video file
 * ([introOf]), nothing is looked up. A file that does not name them gets no button. The player
 * reports where it is ([onPosition]); main thread only.
 */
class SkipIntro {
    /** The video is inside the opening titles, and they were not skipped just now. */
    var offered by mutableStateOf(false)
        private set

    /** They have only just begun: the button shows by itself. Later it comes and goes with the controls. */
    var fresh by mutableStateOf(false)
        private set

    private var chapters: List<Chapter> = emptyList()
    private var durationMs = 0L
    private var intro: LongRange? = null
    private var enteredAtMs: Long? = null

    /** Skipped, and the player is still on its way out of them. */
    private var skipping = false

    /** Another video. */
    fun reset() {
        durationMs = 0
        onChapters(emptyList())
        leave()
    }

    fun onChapters(chapters: List<Chapter>) {
        this.chapters = chapters
        intro = introOf(chapters, durationMs)
    }

    fun onPosition(positionMs: Long, durationMs: Long) {
        if (durationMs != this.durationMs) {
            this.durationMs = durationMs
            intro = introOf(chapters, durationMs)
        }
        val intro = intro
        if (intro == null || positionMs !in intro) return leave()
        val entered = enteredAtMs ?: positionMs.also { enteredAtMs = it }
        fresh = positionMs - entered < SHOWN_MS
        // Not for the last moment: a jump that lands just before the end would bring it back.
        offered = !skipping && intro.last - positionMs >= LAST_MOMENT_MS
    }

    /** The button was tapped: the place to go on from. Null: there is nothing to skip any more. */
    fun skip(): Long? {
        val end = intro?.last?.plus(1) ?: return null
        if (!offered) return null
        skipping = true
        offered = false
        return end
    }

    private fun leave() {
        enteredAtMs = null
        skipping = false
        offered = false
        fresh = false
    }

    private companion object {
        const val SHOWN_MS = 10_000L
        const val LAST_MOMENT_MS = 2_000L
    }
}

/** The button of [SkipIntro], at the bottom right, [bottom] from its edge: above the seek bar. [side]: the width of a camera cut-out. [onGone]: it had the remote and is no longer there. */
@Composable
fun BoxScope.SkipIntroLayer(skipIntro: SkipIntro, controls: Boolean, onSeekTo: (Long) -> Unit, side: Dp = 0.dp, bottom: Dp = 88.dp, onGone: () -> Unit = {}) {
    if (onTv) return TvSkip(skipIntro, controls, onSeekTo, onGone)
    AnimatedVisibility(
        visible = skipIntro.offered && (skipIntro.fresh || controls),
        enter = fadeIn(), exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = side).padding(end = 24.dp, bottom = bottom),
    ) {
        OutlinedButton(
            onClick = { skipIntro.skip()?.let(onSeekTo) },
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Palette.Night.copy(alpha = 0.8f), contentColor = Color.White),
        ) { Text("Skip intro", maxLines = 1) }
    }
}
