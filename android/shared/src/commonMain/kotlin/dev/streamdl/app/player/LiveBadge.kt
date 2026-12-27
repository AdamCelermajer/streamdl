package dev.streamdl.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.WhiteButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette

/** "LIVE" in a small box: coloured while the broadcast is what plays, grey behind it. */
@Composable
fun LiveTag(atTheBroadcast: Boolean = true, modifier: Modifier = Modifier) {
    if (onTv) return Text("Live", modifier.semantics { contentDescription = "Live" }, style = MaterialTheme.typography.titleMedium, color = if (atTheBroadcast) Palette.Amber else Palette.TextDim, maxLines = 1)
    Text(
        "LIVE", style = Overline, color = if (atTheBroadcast) Palette.Ink else Palette.Text, maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp)).background(if (atTheBroadcast) Palette.Rose else Palette.Line)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .semantics { contentDescription = "Live" },
    )
}

/** In the title bar of a live video. [onGoLive]: it is behind the broadcast, and this goes back to it. */
@Composable
fun LiveBadge(onGoLive: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(modifier.padding(end = if (onTv) 0.dp else 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onGoLive != null) {
            WhiteButton(onGoLive) { Text("Go live", maxLines = 1) }
        }
        LiveTag(atTheBroadcast = onGoLive == null)
    }
}

/** Over a live video that broke off, while it is opened again. [small]: the picture-in-picture window. */
@Composable
fun LiveReconnecting(small: Boolean, modifier: Modifier = Modifier) {
    // Dark behind it: the last picture can be a bright one.
    Column(
        modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(if (small) 8.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(if (small) 28.dp else 48.dp), color = Color.White)
        if (!small) {
            Text(
                "Reconnecting", color = Color.White, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
