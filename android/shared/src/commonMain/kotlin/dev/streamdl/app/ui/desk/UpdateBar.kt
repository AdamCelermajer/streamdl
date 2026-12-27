package dev.streamdl.app.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.platform.UpdateOffer
import dev.streamdl.app.platform.Updates
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.StreamDlTheme

/** At the bottom of the window while there is a newer version, until it is closed. */
@Composable
fun UpdateBar(updates: Updates) {
    val offer by updates.offer.collectAsStateWithLifecycle()
    val hidden by updates.hidden.collectAsStateWithLifecycle()
    val now = offer ?: return
    // (What was asked for in Settings is seen everywhere.)
    if (hidden && now.progress == null) return
    StreamDlTheme {
        Column(Modifier.fillMaxWidth().background(Palette.Slate)) {
            HorizontalDivider(color = Palette.Line)
            Row(
                Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Offer(now, updates, Modifier.weight(1f))
                if (now.progress == null) {
                    IconButton(updates::hide, Modifier.size(40.dp)) { Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Palette.TextDim, modifier = Modifier.size(18.dp)) }
                }
            }
        }
    }
}

/** The same in Settings, also after the bar was closed. */
@Composable
fun UpdateRow(updates: Updates) {
    val offer by updates.offer.collectAsStateWithLifecycle()
    val now = offer ?: return
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Offer(now, updates, Modifier.weight(1f))
    }
}

@Composable
private fun RowScope.Offer(offer: UpdateOffer, updates: Updates, modifier: Modifier) {
    val browser = LocalUriHandler.current
    val text = offer.error ?: if (offer.progress == null) "StreamDL ${offer.version} is available" else "StreamDL ${offer.version}"
    Text(
        text, modifier, color = if (offer.error == null) Palette.Text else Palette.Rose, style = MaterialTheme.typography.bodyMedium,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    val progress = offer.progress
    if (progress != null) {
        LinearProgressIndicator({ progress }, Modifier.widthIn(max = 220.dp).weight(1f), color = Palette.Amber, trackColor = Palette.Line, drawStopIndicator = { })
        Text("${(progress * 100).toInt()}%", Modifier.width(48.dp), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        return
    }
    val page = offer.page
    Button(
        onClick = { if (page == null) updates.install() else runCatching { browser.openUri(page) } },
        modifier = Modifier.height(32.dp), shape = RoundedCornerShape(7.dp), contentPadding = PaddingValues(horizontal = 14.dp),
    ) { Text(if (offer.error != null) "Retry" else if (page != null) "Download" else "Update and restart", maxLines = 1) }
}
