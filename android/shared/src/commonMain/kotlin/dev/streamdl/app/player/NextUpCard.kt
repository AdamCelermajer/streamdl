package dev.streamdl.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.WhiteButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.SkipNext
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.cancel

/** The "Next episode" button of the player's title bar. */
@Composable
fun NextEpisodeButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    WhiteButton(onClick, modifier) {
        Icon(Icons.Rounded.SkipNext, contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(6.dp))
        Text("Next episode", maxLines = 1)
    }
}

/**
 * The card of [NextUp] over the video. At the top right, under the title bar: the subtitles and
 * the seek bar at the bottom stay clear. [small]: the picture-in-picture window, which takes no
 * touch: one line says what is going on. [side]: the width of a camera cut-out.
 */
@Composable
fun BoxScope.NextUpLayer(state: NextUpState, nextUp: NextUp, small: Boolean, side: Dp = 0.dp, controls: Boolean = false) {
    val card = state.card ?: return
    val next = state.next ?: return
    if (small) {
        SmallNote(card)
    } else if (onTv) {
        TvNextUp(next, card, controls, onPlay = nextUp::next, onChoose = nextUp::choose, onKeepWatching = nextUp::keepWatching, onCancel = nextUp::cancel)
    } else {
        Card(
            next, card,
            onPlay = nextUp::next, onChoose = nextUp::choose, onKeepWatching = nextUp::keepWatching, onCancel = nextUp::cancel,
            modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = side).padding(start = 16.dp, top = 64.dp, end = 16.dp, bottom = 16.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Card(
    next: NextUpEpisode,
    card: NextUpCard,
    onPlay: () -> Unit,
    onChoose: () -> Unit,
    onKeepWatching: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    // Large text gets a wider card, so that the words and the buttons still fit next to each other.
    val textScale = LocalDensity.current.fontScale
    val heading = if (card == NextUpCard.StillThere) "Are you still watching?" else "Next episode"
    Surface(
        color = Palette.Night, contentColor = Palette.Text, shape = MaterialTheme.shapes.large, shadowElevation = 8.dp,
        // A screen reader says that it came up; the countdown in it stays quiet.
        modifier = modifier.widthIn(max = 304.dp * textScale.coerceIn(1f, 1.5f)).semantics { paneTitle = heading },
    ) {
        Column(Modifier.padding(12.dp)) {
            // With the largest text it can be higher than the screen: the words scroll, the buttons stay.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    EpisodeArtwork(next.picture, next.showPicture, next.title, Modifier.width(96.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small), showTitle = false)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (onTv) Text(heading, style = MaterialTheme.typography.titleMedium) else Text(heading.uppercase(), style = Overline, color = Palette.Amber)
                        Text(next.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                val note = when (card) {
                    is NextUpCard.Offer -> card.seconds?.let { "Starts in $it\u00A0s" }
                    NextUpCard.Choose -> "No stream from the same source"
                    NextUpCard.MobileData -> "You are not on Wi-Fi"
                    NextUpCard.Working -> "Getting the episode..."
                    NextUpCard.Offline -> "You are offline"
                    NextUpCard.StillThere -> null
                }
                if (note != null) {
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (card == NextUpCard.Working) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(note, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (card) {
                    is NextUpCard.Offer, NextUpCard.MobileData -> Button(onClick = onPlay) { Text("Play now") }
                    NextUpCard.Choose -> Button(onClick = onChoose) { Text("Choose a stream") }
                    NextUpCard.Offline -> Button(onClick = onPlay) { Text("Try again") }
                    NextUpCard.StillThere -> Button(onClick = onKeepWatching) { Text("Keep watching") }
                    NextUpCard.Working -> Unit
                }
                TextButton(onClick = onCancel) { Text(if (card == NextUpCard.StillThere) "Stop" else "Cancel") }
            }
        }
    }
}

@Composable
private fun BoxScope.SmallNote(card: NextUpCard) {
    val text = when (card) {
        is NextUpCard.Offer -> card.seconds?.let { "Next episode in $it\u00A0s" } ?: return
        NextUpCard.Working -> "Next episode..."
        NextUpCard.Choose -> "Open to choose a stream"
        NextUpCard.MobileData -> "Open to use mobile data"
        NextUpCard.Offline -> "No connection"
        NextUpCard.StillThere -> "Still watching?"
    }
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.TopCenter).padding(6.dp).clip(MaterialTheme.shapes.extraSmall)
            .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
