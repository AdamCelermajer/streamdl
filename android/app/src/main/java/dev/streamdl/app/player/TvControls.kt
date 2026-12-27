package dev.streamdl.app.player

import android.content.res.ColorStateList
import android.view.ViewGroup
import android.widget.ProgressBar
import androidx.compose.ui.graphics.toArgb
import androidx.media3.ui.PlayerView
import dev.streamdl.app.R
import dev.streamdl.app.ui.theme.Stage

/** The view behind the film on a television takes no keys: the controls are the app's own. */
internal fun quietForTv(view: PlayerView) {
    view.isFocusable = false
    view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    view.findViewById<ProgressBar>(androidx.media3.ui.R.id.exo_buffering)?.indeterminateTintList = ColorStateList.valueOf(Stage.Lamp.toArgb())
}

/** The panel at the right covers a part of the film: the subtitles go to the middle of the rest, where their size can be judged. */
internal fun besidePanel(view: PlayerView, panel: Boolean) {
    val subtitles = view.subtitleView ?: return
    val margin = if (panel) (PANEL_DP * view.resources.displayMetrics.density).toInt() else 0
    val place = subtitles.layoutParams as? ViewGroup.MarginLayoutParams ?: return
    if (place.rightMargin == margin) return
    place.rightMargin = margin
    subtitles.layoutParams = place
}

private const val PANEL_DP = 364
