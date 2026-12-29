package dev.streamdl.app.ui.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.platform.UpdateOffer
import dev.streamdl.app.platform.Updates
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.settings.SettingLine
import dev.streamdl.app.ui.settings.WordOnly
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
    Bar(onClose = updates::hide.takeIf { now.progress == null }) { Offer(now, updates, DeskText.Body) }
}

/** The same place for something the user has to know. */
@Composable
fun NoticeBar(text: String, onClose: () -> Unit) = Bar(onClose) {
    Text(text, Modifier.weight(1f), style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Bar(onClose: (() -> Unit)?, content: @Composable RowScope.() -> Unit) = StreamDlTheme {
    Row(
        Modifier.fillMaxWidth().background(Palette.Slate).height(54.dp).padding(start = PageSide, end = 23.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        if (onClose != null) SquareButton(Ph.Close, "Close", tint = Palette.TextDim, onClick = onClose)
    }
}

/** The same in Settings, also after the bar was closed. */
@Composable
fun UpdateRow(updates: Updates) {
    val offer by updates.offer.collectAsStateWithLifecycle()
    val now = offer ?: return
    SettingLine { Offer(now, updates, DeskText.Body.copy(fontSize = 18.sp)) }
}

@Composable
private fun RowScope.Offer(offer: UpdateOffer, updates: Updates, style: TextStyle) {
    val browser = LocalUriHandler.current
    val text = offer.error ?: if (offer.progress == null) "StreamDL ${offer.version} is available" else "StreamDL ${offer.version}"
    Text(text, Modifier.weight(1f), style = style, color = if (offer.error == null) Palette.Text else Palette.Rose, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val progress = offer.progress
    if (progress != null) {
        TimeLine({ progress }, Modifier.widthIn(max = 220.dp).weight(1f), color = Palette.Text)
        Text("${(progress * 100).toInt()}%", Modifier.width(48.dp), style = DeskText.Figures, color = Palette.TextDim, textAlign = TextAlign.End, maxLines = 1)
        return
    }
    val page = offer.page
    WordOnly(if (offer.error != null) "Try again" else if (page != null) "Download" else "Update and restart", Modifier.padding(horizontal = 12.dp)) {
        if (page == null) updates.install() else runCatching { browser.openUri(page) }
    }
}
