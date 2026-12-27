package dev.streamdl.app.desktop.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.player.NextUp
import dev.streamdl.app.player.NextUpCard
import dev.streamdl.app.player.NextUpState
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.SkipIntro
import dev.streamdl.app.player.StartBar
import dev.streamdl.app.player.waitsForLong
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.hasFocusFirst
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay

/** While there is nothing to see yet, or no more. */
@Composable
internal fun BoxScope.Waiting(session: PlaybackSession) {
    val ui = session.ui
    if (!ui.waiting && !ui.buffering) return
    // Most jumps are over before anybody wants to know.
    var long by remember { mutableStateOf(ui.waiting) }
    LaunchedEffect(Unit) {
        delay(400)
        long = true
    }
    if (long) CircularProgressIndicator(Modifier.align(Alignment.Center).size(48.dp), color = Palette.Text, strokeWidth = 3.dp)
    // Under that, which is in the middle.
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.5f).padding(top = 48.dp, start = PageSide, end = PageSide),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ui.loadingProgress?.let { StartBar(it) }
        val text = if (session.live.reconnecting) "Reconnecting" else ui.loadingText
        text?.let { Text(it, style = DeskText.Body, color = Palette.Text, textAlign = TextAlign.Center) }
        if (ui.waiting && !session.live.reconnecting && session.request.stream != null && waitsForLong()) {
            WordButton("Other streams", Ph.List, Modifier.padding(top = 10.dp), onClick = session::otherStreams)
        }
    }
    // (The bar, which has it else, is not there.)
    if (ui.waiting) Playing(session.request, episode = true, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = PageSide, end = PageSide, bottom = 35.dp))
}

/** What went wrong, in the place of the video, and the ways on from there. */
@Composable
internal fun BoxScope.Problem(message: String, onRetry: (() -> Unit)?, onOther: (() -> Unit)?, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.Ink))
    SquareButton(Ph.Back, "Back", Modifier.offset(x = PageSide - 9.dp, y = 18.dp), onClick = onBack)
    Column(
        Modifier.align(Alignment.Center).padding(horizontal = PageSide, vertical = 78.dp).widthIn(max = 560.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        // A long text in a small window scrolls: the buttons stay.
        Text(message, style = DeskText.Head, color = Palette.Text, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                onRetry != null -> DeskButton("Try again", Modifier.hasFocusFirst(), Ph.Retry, main = true, onClick = onRetry)
                onOther == null -> DeskButton("Back", Modifier.hasFocusFirst(), Ph.Back, main = true, onClick = onBack)
            }
            if (onOther != null) {
                if (onRetry != null) WordButton("Other streams", Ph.List, onClick = onOther) else DeskButton("Other streams", Modifier.hasFocusFirst(), Ph.List, main = true, onClick = onOther)
            }
        }
    }
}

/** [bottom]: from the edge of the window. */
@Composable
internal fun BoxScope.SkipIntroButton(skipIntro: SkipIntro, controls: Boolean, bottom: Dp, onSeekTo: (Long) -> Unit) {
    AnimatedVisibility(
        visible = skipIntro.offered && (skipIntro.fresh || controls), enter = fadeIn(), exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = PageSide, bottom = bottom),
    ) { DeskButton("Skip intro", icon = Ph.Next, main = true) { skipIntro.skip()?.let(onSeekTo) } }
}

/** The episode after this one, near the end of it. At the top: the subtitles and the bar stay clear. */
@Composable
internal fun BoxScope.NextUpPopup(state: NextUpState, nextUp: NextUp) {
    val card = state.card ?: return
    val next = state.next ?: return
    val heading = if (card == NextUpCard.StillThere) "Are you still watching?" else "Next episode"
    Column(
        Modifier.align(Alignment.TopEnd).padding(PageSide).widthIn(max = 440.dp).popup().semantics { paneTitle = heading }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press) event.changes.forEach { it.consume() }
                    }
                }
            }
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            EpisodeArtwork(next.picture, next.showPicture, next.title, Modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(6.dp)), showTitle = false)
            Column(Modifier.weight(1f)) {
                Text(heading, style = DeskText.Small, color = Palette.TextDim, maxLines = 1)
                Text(next.title.ifBlank { next.name }, style = DeskText.Head, color = Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val note = when (card) {
                    is NextUpCard.Offer -> card.seconds?.let { "Starts in $it\u00A0s" }
                    NextUpCard.Choose -> "No stream from the same source"
                    NextUpCard.MobileData -> "You are not on Wi-Fi"
                    NextUpCard.Working -> "Getting the episode"
                    NextUpCard.Offline -> "You are offline"
                    NextUpCard.StillThere -> null
                }
                if (note != null) Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (card == NextUpCard.Working) SmallWait()
                    Text(note, style = DeskText.Small, color = Palette.TextDim, maxLines = 1)
                }
            }
        }
        Row(Modifier.height(54.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when (card) {
                is NextUpCard.Offer, NextUpCard.MobileData -> DeskButton("Play now", icon = Ph.Play, main = true, onClick = nextUp::next)
                NextUpCard.Choose -> DeskButton("Choose a stream", icon = Ph.List, main = true, onClick = nextUp::choose)
                NextUpCard.Offline -> DeskButton("Try again", icon = Ph.Retry, main = true, onClick = nextUp::next)
                NextUpCard.StillThere -> DeskButton("Keep watching", icon = Ph.Play, main = true, onClick = nextUp::keepWatching)
                NextUpCard.Working -> Unit
            }
            WordButton(if (card == NextUpCard.StillThere) "Stop" else "Cancel", Ph.Close, onClick = nextUp::cancel)
        }
    }
}
