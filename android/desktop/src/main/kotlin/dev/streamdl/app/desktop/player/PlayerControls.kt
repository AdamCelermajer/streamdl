package dev.streamdl.app.desktop.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.live.clockText
import dev.streamdl.app.player.LiveTag
import dev.streamdl.app.player.NextEpisodeButton
import dev.streamdl.app.player.NextUpLayer
import dev.streamdl.app.player.OthersAfterAWhile
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.PlayerMenuPanel
import dev.streamdl.app.player.PlayerProblem
import dev.streamdl.app.player.ReconnectingText
import dev.streamdl.app.player.SkipIntroLayer
import dev.streamdl.app.player.SoundLogo
import dev.streamdl.app.player.StartBar
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Replay10
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.Subtitles
import dev.streamdl.app.ui.icons.VolumeUp
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay

/** Not quite transparent: Windows gives a click on nothing at all to the window below. */
private val Glass = Color(0x01000000)

/** Everything over the picture. */
@Composable
internal fun PlayerControls(player: DesktopPlayer, controls: ControlsWindow) {
    val session = player.session
    key(session) { Controls(player, session, controls) }
}

@Composable
private fun Controls(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow) {
    val ui = session.ui
    val nextUp = player.episodes.nextUp
    val next by nextUp.state.collectAsState()
    val mpv = player.mpv.state.collectAsState()
    val missing by remember { derivedStateOf { mpv.value.missing } }
    val error = missing ?: ui.error
    Box(Modifier.fillMaxSize().background(Glass).videoMouse(player)) {
        if (error != null) {
            PlayerProblem(
                error, canRetry = ui.canRetry && session.request.stream != null && missing == null, canOther = session.request.stream != null,
                onRetry = player::retry, onOther = session::otherStreams, onBack = player::close,
            )
            return@Box
        }
        if (session.live.sound) SoundLogo(session.request)
        Waiting(session)
        val fade = tween<Float>(200)
        // (Not behind a menu: the keys would go through them, too.)
        val bars = controls.shown && controls.menu == null && !ui.over
        AnimatedVisibility(bars || ui.waiting, Modifier.align(Alignment.TopCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            TopBar(session, onClose = player::close, onNext = if (next.next != null) nextUp::next else null)
        }
        AnimatedVisibility(bars && !ui.waiting, Modifier.align(Alignment.BottomCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            BottomBar(player, session, controls, mpv::value)
        }
        if (!ui.waiting && !ui.over) SkipIntroLayer(player.episodes.skipIntro, controls.shown, onSeekTo = session::seekTo)
        NextUpLayer(next, nextUp, small = false)
        controls.menu?.let { Menu(it, player, session, controls) }
    }
}

/** A click on the picture, and the wheel over it. */
private fun Modifier.videoMouse(player: DesktopPlayer): Modifier = this
    .pointerInput(player) {
        awaitEachGesture {
            awaitFirstDown()
            if (waitForUpOrCancellation() != null) player.onClick()
        }
    }
    .pointerInput(player) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Scroll && !event.changes.first().isConsumed) player.onWheel(event.changes.first().scrollDelta.y.toDouble())
            }
        }
    }

/** While there is nothing to see yet, or no more. */
@Composable
private fun BoxScope.Waiting(session: PlaybackSession) {
    val ui = session.ui
    val waits = ui.waiting || ui.buffering
    if (!waits) return
    // Most jumps are over before anybody wants to know.
    var long by remember { mutableStateOf(ui.waiting) }
    LaunchedEffect(Unit) {
        delay(400)
        long = true
    }
    if (long) CircularProgressIndicator(Modifier.align(Alignment.Center).size(48.dp), color = Palette.Amber)
    if (session.live.reconnecting) ReconnectingText() else if (ui.waiting && session.request.stream != null) OthersAfterAWhile(session::otherStreams)
    ui.loadingText?.let { text ->
        // Under the spinner, which is in the middle.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.5f).padding(top = 48.dp, start = 32.dp, end = 32.dp)) {
            Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                ui.loadingProgress?.let { StartBar(it) }
                Text(text, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun TopBar(session: PlaybackSession, onClose: () -> Unit, onNext: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Control(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClose)
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(session.request.title, style = MaterialTheme.typography.titleMedium, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            session.request.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (session.live.live) LiveTag() else onNext?.let { NextEpisodeButton(it) }
    }
}

@Composable
private fun BottomBar(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, mpv: () -> MpvState) {
    val ui = session.ui
    val live = session.live.live
    val length = ui.durationMs
    // In whole seconds: nothing is drawn again for less.
    val now by remember { derivedStateOf { ui.positionMs / 1000 * 1000 } }
    val loaded by remember { derivedStateOf { if (ui.positionMs >= 0) session.loadedUntil(player.mpv.loadedMs) / 1000 * 1000 else 0 } }
    // While it is dragged the time is where the mouse is, not where the video is.
    var dragged by remember { mutableStateOf<Float?>(null) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))).padding(horizontal = 20.dp, vertical = 12.dp)) {
        // What a small window has no room for: first the volume is only the button (the wheel and the keys change it, too), then
        // the time is above the buttons.
        val withVolume = maxWidth >= 640.dp
        val inOneRow = maxWidth >= 540.dp
        val time = @Composable {
            if (length > 0 && !live) {
                Text(
                    "${clockText(dragged?.let { (it * length).toLong() } ?: now)} / ${clockText(length)}",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.Text, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
        Column {
            Spacer(Modifier.height(32.dp))
            if (length > 0 && !live) {
                Bar(
                    value = { now.toFloat() / length }, name = "Time", modifier = Modifier.fillMaxWidth(),
                    loaded = { loaded.toFloat() / length },
                    onMove = { dragged = it },
                    onDone = {
                        dragged = null
                        session.seekTo((it * length).toLong().coerceIn(0, maxOf(0, length - 1000)))
                    },
                    onHeld = { controls.held = it },
                    label = { clockText((it * length).toLong()) },
                )
            }
            if (!inOneRow) time()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (inOneRow) 4.dp else 0.dp)) {
                Control(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (ui.playing) "Pause" else "Play", session::togglePlay)
                if (!live) {
                    Control(Icons.Rounded.Replay10, "Back 10 seconds") { session.seekBy(-10_000) }
                    Control(Icons.Rounded.Forward10, "Forward 10 seconds") { session.seekBy(10_000) }
                }
                val silent = mpv().muted || mpv().volume == 0
                Control(if (silent) VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (mpv().muted) "Sound on" else "Sound off", player::toggleMuted)
                if (withVolume) Bar({ if (mpv().muted) 0f else mpv().volume / 100f }, "Volume", Modifier.width(96.dp), onMove = { player.setVolume((it * 100).toInt()) }, onHeld = { controls.held = it })
                if (inOneRow) time()
                Spacer(Modifier.weight(1f))
                if (!session.live.sound) Control(Icons.Rounded.Subtitles, "Subtitles") { controls.menu = PlayerMenu.SUBTITLES }
                Control(Icons.Rounded.Settings, "Audio and speed") { controls.menu = PlayerMenu.SETTINGS }
                Control(if (player.fullScreen.on) FullScreenExit else FullScreenEnter, "Full screen", player.fullScreen::toggle)
            }
        }
    }
}

@Composable
private fun BoxScope.Menu(menu: PlayerMenu, player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow) {
    // (Read again when mpv lists other tracks, or another choice was made.)
    val state by player.mpv.state.collectAsState()
    var choices by remember { mutableStateOf(0) }
    val content = remember(menu, state.tracks, choices) { session.menuContent(menu).let { if (session.live.live) it.copy(speeds = emptyList()) else it } }
    var style by remember { mutableStateOf(session.prefs.subtitleStyle) }
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    DisposableEffect(focus) {
        controls.step = { forward ->
            input.requestInputMode(InputMode.Keyboard)
            focus.moveFocus(if (forward) FocusDirection.Next else FocusDirection.Previous)
        }
        onDispose { controls.step = {} }
    }
    fun chosen(choose: () -> Unit) {
        choose()
        choices++
    }
    PlayerMenuPanel(
        menu, content,
        onSubtitle = { chosen { session.chooseSubtitle(it) } }, onAudio = { chosen { session.chooseAudio(it) } }, onSpeed = { chosen { session.chooseSpeed(it) } },
        onDismiss = { controls.menu = null },
        subtitleStyle = style,
        onSubtitleStyle = {
            style = it
            player.setStyle(it)
        },
    )
}

@Composable
private fun Control(icon: ImageVector, name: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = name, tint = Palette.Text) }
}
