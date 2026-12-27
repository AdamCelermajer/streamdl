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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.live.clockText
import dev.streamdl.app.player.LiveTag
import dev.streamdl.app.player.NextUpLayer
import dev.streamdl.app.player.OthersAfterAWhile
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerProblem
import dev.streamdl.app.player.ReconnectingText
import dev.streamdl.app.player.SkipIntroLayer
import dev.streamdl.app.player.SoundLogo
import dev.streamdl.app.player.StartBar
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.FullScreen
import dev.streamdl.app.ui.icons.FullScreenExit
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MusicNote
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Replay10
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.SkipNext
import dev.streamdl.app.ui.icons.Subtitles
import dev.streamdl.app.ui.icons.VolumeUp
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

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
    Box(Modifier.fillMaxSize().background(Glass).videoMouse(player, controls)) {
        val fade = tween<Float>(200)
        val bars = controls.shown && !ui.over && error == null
        val bar = bars && !ui.waiting
        LaunchedEffect(bar) { if (!bar && controls.open != null) controls.open(null) }
        if (error != null) {
            PlayerProblem(
                error, canRetry = ui.canRetry && session.request.stream != null && missing == null, canOther = session.request.stream != null,
                onRetry = player::retry, onOther = session::otherStreams, onBack = player::close,
            )
            return@Box
        }
        if (session.live.sound) SoundLogo(session.request)
        Waiting(session)
        AnimatedVisibility(bars || ui.waiting, Modifier.align(Alignment.TopCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            TopBar(session, controls, onClose = player::close)
        }
        val room = roomOf(windowDp().width / LocalDensity.current.fontScale.coerceAtLeast(1f))
        // Where the button of the open menu is.
        val button = remember { mutableStateOf<Rect?>(null) }
        val speed = remember { mutableStateOf(session.speed) }
        AnimatedVisibility(bar, Modifier.align(Alignment.BottomCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            BottomBar(player, session, controls, room, mpv::value, button, speed::value, onNext = if (next.next != null) nextUp::next else null)
        }
        // (Above the time that stands over the mouse on the bar, and not half behind a menu.)
        if (!ui.waiting && !ui.over && controls.open == null) SkipIntroLayer(player.episodes.skipIntro, controls.shown, onSeekTo = session::seekTo, bottom = 108.dp + room.timeAbove)
        NextUpLayer(next, nextUp, small = false)
        val menu = controls.open
        if (menu != null && bar) OpenMenu(menu, button::value, lift = 22.dp + room.timeAbove, player, session, controls, speed, next = next.next != null)
    }
}

/** What a window has room for. A small one shows first the volume only as a button (the wheel and the keys change it, too), then the time above the buttons. */
private class BarRoom(val volume: Boolean, val oneRow: Boolean) {
    val button = if (oneRow) 38.dp else 34.dp
    val timeAbove = if (oneRow) 0.dp else 24.dp
}

private fun roomOf(width: Float) = BarRoom(volume = width >= 700, oneRow = width >= 600)

/** A click on the picture, and the wheel over it. */
private fun Modifier.videoMouse(player: DesktopPlayer, controls: ControlsWindow): Modifier = this
    .pointerInput(player) {
        awaitEachGesture {
            awaitFirstDown()
            if (waitForUpOrCancellation() == null) return@awaitEachGesture
            // (Beside an open menu it only closes that.)
            if (controls.open != null) controls.open(null) else player.onClick()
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

/** They stay while the mouse is on this. */
@Composable
private fun Modifier.staysUnderMouse(controls: ControlsWindow): Modifier {
    DisposableEffect(controls) { onDispose { controls.under = false } }
    return pointerInput(controls) {
        awaitPointerEventScope {
            while (true) {
                when (awaitPointerEvent(PointerEventPass.Initial).type) {
                    PointerEventType.Enter, PointerEventType.Move -> controls.under = true
                    PointerEventType.Exit -> controls.under = false
                }
            }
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
private fun TopBar(session: PlaybackSession, controls: ControlsWindow, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.67f), Color.Transparent))).padding(start = 14.dp, top = 12.dp, end = 20.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        // (Its name is not shown: there is no room above it, and everybody knows it.)
        Box(
            Modifier.staysUnderMouse(controls).size(36.dp).handOverLink().press(onClick = onClose).semantics { contentDescription = "Back" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f)) {
            Text(session.request.title, style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            session.request.subtitle?.let { Text(it, style = DeskText.Under, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (session.live.live) LiveTag()
    }
}

@Composable
private fun BottomBar(
    player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, room: BarRoom, mpv: () -> MpvState, button: MutableState<Rect?>, speed: () -> Float,
    onNext: (() -> Unit)?,
) {
    val ui = session.ui
    val live = session.live.live
    val length = ui.durationMs
    val timed = length > 0 && !live
    // While it is dragged the time is where the mouse is, not where the video is.
    val dragged = remember { mutableStateOf<Float?>(null) }
    Box(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.87f)))).padding(start = 18.dp, end = 18.dp, top = 110.dp),
    ) {
        Column(
            // (A click between two buttons or just below them is none on the picture.)
            Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }.padding(bottom = 12.dp).staysUnderMouse(controls),
        ) {
            if (timed) TimeBar(player, session, controls, length, dragged)
            if (timed && !room.oneRow) Clock(session, length, dragged, Modifier.height(room.timeAbove).padding(start = 6.dp))
            Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (room.oneRow) 2.dp else 0.dp)) {
                BarButton(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (ui.playing) "Pause" else "Play", room.button, onClick = session::togglePlay)
                if (!live) {
                    BarButton(Icons.Rounded.Replay10, "Back 10 seconds", room.button) { session.seekBy(-10_000) }
                    BarButton(Icons.Rounded.Forward10, "Forward 10 seconds", room.button) { session.seekBy(10_000) }
                    if (onNext != null) BarButton(Icons.Rounded.SkipNext, "Next episode", room.button, onClick = onNext)
                }
                val muted = mpv().muted
                BarButton(
                    if (muted || mpv().volume == 0) VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (muted) "Sound on" else "Sound off", room.button, onClick = player::toggleMuted,
                )
                if (room.volume) {
                    val set = { part: Float -> player.setVolume((part * 100).roundToInt()) }
                    Bar(
                        { if (mpv().muted) 0f else mpv().volume / 100f }, "Volume", { "${(it * 100).roundToInt()}%" }, Modifier.padding(start = 6.dp, end = 12.dp).width(84.dp),
                        color = Palette.Text, knob = false, onMove = set, onDone = set, onHeld = { controls.held = it },
                    )
                }
                if (timed && room.oneRow) Clock(session, length, dragged, Modifier.padding(start = 6.dp))
                Spacer(Modifier.weight(1f))
                if (!live) MenuButton(BarMenu.Speed, controls, button) { modifier, on, open ->
                    BarPress("Speed", modifier, on, open) {
                        Text(speedText(speed()), style = DeskText.Figures.merge(DeskText.Strong), color = Palette.Text, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = if (room.oneRow) 10.dp else 6.dp))
                    }
                }
                if (mpv().tracks.any { it.kind == "audio" }) MenuButton(BarMenu.Sound, controls, button) { modifier, on, open -> BarButton(Icons.Rounded.MusicNote, "Audio", room.button, modifier, on, open) }
                if (!session.live.sound) MenuButton(BarMenu.Subtitles, controls, button) { modifier, on, open -> BarButton(Icons.Rounded.Subtitles, "Subtitles", room.button, modifier, on, open) }
                if (hasMore(session, onNext != null)) MenuButton(BarMenu.More, controls, button) { modifier, on, open -> BarButton(Icons.Rounded.Settings, "Settings", room.button, modifier, on, open) }
                val full = player.fullScreen.on
                BarButton(if (full) Icons.Rounded.FullScreenExit else Icons.Rounded.FullScreen, if (full) "Leave full screen" else "Full screen", room.button, onClick = player.fullScreen::toggle)
            }
        }
    }
}

@Composable
private fun TimeBar(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, length: Long, dragged: MutableState<Float?>) {
    val ui = session.ui
    // In whole seconds: nothing is drawn again for less.
    val now by remember { derivedStateOf { ui.positionMs / 1000 * 1000 } }
    val loaded by remember { derivedStateOf { if (ui.positionMs >= 0) session.loadedUntil(player.mpv.loadedMs) / 1000 * 1000 else 0 } }
    Bar(
        value = { now.toFloat() / length }, name = "Time", label = { clockText((it * length).toLong()) }, modifier = Modifier.fillMaxWidth(),
        loaded = { loaded.toFloat() / length },
        onMove = { dragged.value = it },
        onDone = {
            dragged.value = null
            session.seekTo((it * length).toLong().coerceIn(0, maxOf(0, length - 1000)))
        },
        onHeld = { controls.held = it },
    )
}

/** Where the video is, and how long it is. */
@Composable
private fun Clock(session: PlaybackSession, length: Long, dragged: State<Float?>, modifier: Modifier) {
    val now by remember(length) { derivedStateOf { dragged.value?.let { (it * length).toLong() / 1000 } ?: (session.ui.positionMs / 1000) } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(clockText(now * 1000), style = DeskText.Figures, color = Palette.Text, maxLines = 1, softWrap = false)
        Text(" / ${clockText(length)}", style = DeskText.Figures, color = Palette.TextDim, maxLines = 1, softWrap = false)
    }
}

/** A button with a menu: it tells [button] where it is while that is open, and has the focus again after it. */
@Composable
private fun MenuButton(menu: BarMenu, controls: ControlsWindow, button: MutableState<Rect?>, content: @Composable (Modifier, Boolean, () -> Unit) -> Unit) {
    val open = controls.open == menu
    val focus = remember { FocusRequester() }
    DisposableEffect(open) {
        onDispose {
            if (!open) return@onDispose
            if (controls.open == null) {
                button.value = null
                runCatching { focus.requestFocus() }
            }
        }
    }
    content(if (open) Modifier.focusRequester(focus).onGloballyPositioned { button.value = it.boundsInRoot() } else Modifier.focusRequester(focus), open) { controls.open(if (open) null else menu) }
}
