package dev.streamdl.app.player

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.R
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.OutlinedButton
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.StreamDlTheme
import dev.streamdl.app.ui.theme.posterFor
import dev.streamdl.app.ui.tv.Curtain
import dev.streamdl.app.ui.tv.MessagePage

/**
 * What is drawn around the video. The video and its controls (seek bar, play/pause, 10 s
 * back/forward, the subtitle and settings buttons) are Media3's [androidx.media3.ui.PlayerView],
 * passed in as [videoView]. This screen adds a title bar with Back, shown and faded exactly with
 * the controls; the menus of the subtitle and settings buttons ([PlayerMenuPanel], the subtitle
 * menu also holds the subtitle style); the button and the card of the next episode ([NextUp]);
 * and the error message with "Try again" and "Other streams".
 */
@Composable
internal fun PlayerScreen(
    state: PlayerUiState,
    videoView: View?,
    onBack: () -> Unit,
    /** "Try again" on the error screen. */
    onRetry: () -> Unit,
    /** "Other streams" on the error screen, and while a stream ([hasOthers]) takes long to start. */
    onOtherStreams: () -> Unit,
    /** The subtitle menu changed the style. */
    onSubtitleStyle: (SubtitleStyle) -> Unit,
    /** A line of the subtitle menu ([MenuChoice.id]). */
    onSubtitleChoice: (Int) -> Unit,
    /** A line of the audio part of the settings menu. */
    onAudioChoice: (Int) -> Unit,
    onSpeedChoice: (Float) -> Unit,
    onCloseMenu: () -> Unit,
    /** The "Next episode" button and card. */
    nextUp: NextUp,
    skipIntro: SkipIntro,
    onSeekTo: (Long) -> Unit,
    /** Back to the broadcast. */
    onGoLive: () -> Unit = {},
    /** "Open in another app", in the settings menu and on the error screen. Null: not offered. */
    otherPlayer: String? = null,
    onOtherPlayer: () -> Unit = {},
    /** It is a stream: there may be other ones. */
    hasOthers: Boolean = false,
    /** On a television: what its controls do. */
    tv: TvDoes? = null,
    onHideControls: () -> Unit = {},
    playingId: () -> String = { "" },
    season: () -> Int? = { null },
    onSubtitleDelay: (Int) -> Unit = {},
    onSubtitleHeight: (Int) -> Unit = {},
    onSoundDelay: (Int) -> Unit = {},
    /** An open menu covers so many pixels of the screen from below. */
    onMenuCovers: (Int) -> Unit = {},
) {
    val next by nextUp.state.collectAsState()
    // The app's own theme (charcoal and amber), also for the menus and the error screen.
    StreamDlTheme {
        // The controls keep clear of a camera cut-out, the same distance on both sides (the cut-out
        // is on one side only; the seek bar would otherwise run to the other edge).
        val cutout = WindowInsets.displayCutout.asPaddingValues()
        val direction = LocalLayoutDirection.current
        // (And of the edges of a television, which are not seen as well.)
        val side: Dp = maxOf(cutout.calculateStartPadding(direction), cutout.calculateEndPadding(direction), if (onTv) 56.dp else 0.dp)
        val sidePx = with(LocalDensity.current) { side.roundToPx() }

        // With a remote Back is on the way out of everything: first of the controls, then of the video.
        if (onTv && state.controlsVisible && state.menu == null && state.error == null && !state.waiting) MenuBackHandler(onHideControls)

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (videoView != null) {
                AndroidView(
                    factory = { videoView },
                    update = { view ->
                        if (!onTv) keepControlsClear(view, sidePx)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (onTv && state.error == null && !state.inPip) TvWaiting(state, hasOthers, onOtherStreams)

            if (!onTv && state.waiting && state.error == null && !state.inPip) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(48.dp), color = Color.White)
            }

            if (!onTv && hasOthers && state.waiting && state.error == null && !state.inPip) OthersAfterAWhile(onOtherStreams)

            if (state.reconnecting && state.error == null) LiveReconnecting(small = state.inPip, modifier = Modifier.align(Alignment.Center))

            val loadingText = state.loadingText
            if (loadingText != null && (state.waiting && !onTv || state.buffering) && state.error == null && !state.inPip) {
                // Under the spinner, which is in the middle of the screen.
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.5f).padding(top = 48.dp, start = 32.dp, end = 32.dp)) {
                    Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                        state.loadingProgress?.takeIf { state.waiting }?.let { StartBar(it) }
                        // (On a television the panel begins two lines below.)
                        Text(if (onTv) loadingText.replace("\n", ", ") else loadingText, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                }
            }

            // The title bar is part of the controls: while the video loads it is shown alone (with
            // Back); after that it has the alpha of the controller's own fade, frame by frame, so the
            // two come and go as one.
            val waitingAlpha by animateFloatAsState(if (state.waiting) 1f else 0f, tween(250), label = "waiting")
            val barAlpha by remember { derivedStateOf { if (state.inPip || state.error != null) 0f else maxOf(if (onTv) 0f else waitingAlpha, state.controlsAlpha) } }
            // (Only whether it is there: how much of it is read where it is drawn.)
            val barShown by remember { derivedStateOf { barAlpha > 0f } }
            if (barShown && tv != null) TvControls(
                state.film, tv, alpha = { barAlpha }, live = state.live, seeks = !state.unseekable, hasNext = next.next != null && !state.live, hasEpisodes = next.episodes.isNotEmpty() && !state.live,
                onNext = nextUp::next, onVersions = if (hasOthers && !state.live) onOtherStreams else null, onGoLive = if (state.behindLive) onGoLive else null, elsewhere = state.live && otherPlayer != null,
            )
            else if (barShown) {
                TitleBar(
                    state,
                    side = side,
                    onBack = onBack,
                    onNext = if (next.next != null && !state.live) nextUp::next else null,
                    onGoLive = if (state.behindLive) onGoLive else null,
                    modifier = Modifier.align(Alignment.TopStart).graphicsLayer { alpha = barAlpha },
                )
            }

            SwipeHint(state.swipe, Modifier.align(Alignment.TopCenter).padding(top = 72.dp))

            if (state.error == null && !state.waiting && !state.inPip) SkipIntroLayer(skipIntro, state.controlsVisible, onSeekTo, side, onGone = { state.film.goTo(TvKey.Play) })
            if (state.error == null) NextUpLayer(next, nextUp, small = state.inPip, side = side, controls = barShown)

            val menu = state.menu
            val soundDelay = SoundDelay(state.soundDelayMs, onSoundDelay)
            val look = SubtitleLook(state.subtitleStyle, onSubtitleStyle, background = true, state.subtitleDelayMs, onSubtitleDelay, state.subtitleHeight, onSubtitleHeight)
            if (tv != null && state.film.episodesOpen && !state.inPip && state.error == null) TvEpisodesPanel(
                next.episodes, season(), playingId(),
                onChoose = {
                    state.film.episodesOpen = false
                    nextUp.chooseEpisode(it)
                },
                onDismiss = tv.leaveEpisodes,
            )
            if (menu != null && tv != null && !state.inPip && state.error == null) TvPlayerPanel(
                menu, state.menuContent, state.film.forSpeed, look, onSubtitleChoice, onAudioChoice, onSpeedChoice, otherPlayer, onOtherPlayer, onCloseMenu,
                soundDelay.takeIf { state.film.sounds },
            )
            else if (menu != null && !state.inPip && state.error == null) {
                PlayerMenuPanel(
                    menu = menu,
                    content = state.menuContent,
                    look = look,
                    onSubtitle = onSubtitleChoice,
                    onAudio = onAudioChoice,
                    onSpeed = onSpeedChoice,
                    onDismiss = onCloseMenu,
                    onCovers = onMenuCovers,
                    otherPlayer = otherPlayer,
                    onOtherPlayer = onOtherPlayer,
                    soundDelay = soundDelay,
                )
            }

            state.error?.let { message ->
                // The small window has room for the words only; the system gives it its buttons.
                if (state.inPip) SmallMessage(message, Modifier.fillMaxSize().background(Color.Black)) else ErrorMessage(
                    message = message,
                    canRetry = state.canRetry,
                    onRetry = onRetry,
                    onOtherStreams = onOtherStreams,
                    onClose = onBack,
                    otherPlayer = otherPlayer,
                    onOtherPlayer = onOtherPlayer,
                    // (The picture it stopped at can still be there.)
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                )
            }
        }
    }
}

/**
 * The controls stay [side] pixels away from both edges, the dark layer behind them goes to the edges. The
 * bottom bar has no dark strip of its own (it would end where the controls do): the layer is darker there.
 */
internal fun keepControlsClear(playerView: View, side: Int) {
    val controller = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_controller) ?: return
    if (controller.clipToPadding) {
        controller.clipToPadding = false
        controller.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.background = null
        controller.findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x99000000.toInt(), 0x99000000.toInt(), 0xE0000000.toInt()),
        )
    }
    controller.setPadding(side, 0, side, 0)
}

/** Until the first picture: the lamp is on in the window, and under it stands what is coming. */
@Composable
private fun BoxScope.TvWaiting(state: PlayerUiState, hasOthers: Boolean, onOtherStreams: () -> Unit) {
    Curtain(state.waiting && !state.pictured) {
        Column(Modifier.fillMaxSize().padding(top = 352.dp, start = 160.dp, end = 160.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(state.title, style = posterFor(state.title, MaterialTheme.typography.headlineMedium), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            state.subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(state.loadingText?.replace("\n", ", ") ?: "Starting", Modifier.padding(top = 22.dp, bottom = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Read, textAlign = TextAlign.Center, maxLines = 2)
            // Its room is there from the beginning: nothing moves.
            Box(Modifier.width(260.dp).height(4.dp)) { state.loadingProgress?.let { StartBar(it) } }
        }
    }
    if (hasOthers && state.waiting) OthersAfterAWhile(onOtherStreams)
}

/** Back, the title and, in a series, "Next episode" ([onNext]). Lies on the controller's own dark scrim. */
@Composable
private fun TitleBar(state: PlayerUiState, side: Dp, onBack: () -> Unit, onNext: (() -> Unit)?, onGoLive: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = side).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
        }
        Column(Modifier.weight(1f).padding(start = 4.dp, end = 8.dp)) {
            Text(state.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            state.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onNext != null) NextEpisodeButton(onNext)
        if (state.live) LiveBadge(onGoLive)
    }
}

@Composable
private fun SmallMessage(message: String, modifier: Modifier = Modifier) {
    Box(modifier.padding(8.dp), contentAlignment = Alignment.Center) {
        Text(
            message, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall,
            maxLines = 5, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The message shown in place of the video. A stream can be tried again or swapped for another one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ErrorMessage(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onOtherStreams: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    otherPlayer: String? = null,
    onOtherPlayer: () -> Unit = {},
) {
    if (onTv) return MessagePage(
        if (canRetry) "This version does not play" else "This cannot be played", message, if (canRetry) "Try again" else "Close", if (canRetry) onRetry else onClose, Modifier.background(Stage.Room),
        more = listOfNotNull(if (canRetry) "Other versions" to onOtherStreams else null, otherPlayer?.let { it to onOtherPlayer }),
    )
    Column(
        modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        // A long text in a large size scrolls: the buttons stay on the screen.
        Text(
            message, color = Color.White, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (canRetry) {
                Button(onClick = onRetry) { Text("Try again") }
                OutlinedButton(onClick = onOtherStreams) { Text("Other streams") }
                TextButton(onClick = onClose) { Text("Close") }
            } else {
                Button(onClick = onClose) { Text("Close") }
            }
            if (otherPlayer != null) TextButton(onClick = onOtherPlayer) { Text(otherPlayer) }
        }
    }
}
