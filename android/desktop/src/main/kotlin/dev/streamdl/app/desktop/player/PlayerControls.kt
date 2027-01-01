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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.streamdl.app.desktop.SmallWindow
import dev.streamdl.app.live.clockText
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.SoundLogo
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.roundToInt

/** Not quite transparent: Windows gives a click on nothing at all to the window below. */
internal val Glass = Color(0x01000000)

/** Weaker text on the picture. */
internal val Dim = Palette.Text.copy(alpha = 0.66f)
internal val Faint = Palette.Text.copy(alpha = 0.44f)

/** Everything over the picture. */
@Composable
internal fun PlayerControls(player: DesktopPlayer, controls: ControlsWindow) {
    val session = player.session
    key(session) { if (player.small.on) SmallControls(player, session, controls) else Controls(player, session, controls) }
}

@Composable
private fun Controls(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow) {
    val ui = session.ui
    val nextUp = player.episodes.nextUp
    val next by nextUp.state.collectAsState()
    val mpv = player.mpv.state.collectAsState()
    val missing by remember { derivedStateOf { mpv.value.missing } }
    val error = missing ?: ui.error
    val window = windowDp()
    SideEffect { controls.height = window.height }
    Box(Modifier.fillMaxSize().background(Glass).videoMouse(player, controls)) {
        val fade = tween<Float>(200)
        val bars = controls.shown && !ui.over && error == null
        val bar = bars && !ui.waiting
        LaunchedEffect(bar) { if (!bar && controls.open != null) controls.open(null) }
        if (error != null) {
            val stream = session.request.stream != null
            Problem(error, onRetry = if (ui.canRetry && stream && missing == null) player::retry else null, onOther = if (stream) session::otherStreams else null, onBack = player::close)
            return@Box
        }
        if (session.live.sound) SoundLogo(session.request)
        val room = roomOf(window.width / LocalDensity.current.fontScale.coerceAtLeast(1f))
        AnimatedVisibility(bars || ui.waiting, Modifier.align(Alignment.TopCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))) {
                SquareButton(Ph.Back, "Back", Modifier.staysUnderMouse(controls).offset(x = PageSide - 9.dp, y = 18.dp).handOverLink(), onClick = player::close)
                val silent by remember { derivedStateOf { mpv.value.silent } }
                if (silent) Text("No sound: the sound output does not respond", Modifier.align(Alignment.TopCenter).padding(top = 28.dp, start = 80.dp, end = 80.dp), style = DeskText.Body, color = Palette.Text, textAlign = TextAlign.Center)
            }
        }
        Waiting(session)
        // Where the button of the open menu is.
        val button = remember { mutableStateOf<Offset?>(null) }
        AnimatedVisibility(bar, Modifier.align(Alignment.BottomCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            BottomBar(player, session, controls, room, mpv::value, button, onNext = if (next.next != null) nextUp::next else null)
        }
        val above = OverBar + room.timeAbove
        if (!ui.waiting && !ui.over && controls.open == null) SkipIntroButton(player.episodes.skipIntro, controls.shown, bottom = above, onSeekTo = session::seekTo)
        NextUpPopup(next, nextUp)
        val menu = controls.open
        if (menu != null && bar) OpenMenu(menu, button::value, above, player, session, controls, next = next.next != null)
    }
}

/** From the bottom of the window to what stands above the bar: the line for the time is never covered. */
private val OverBar = 116.dp

/** What a window has room for. A small one shows first the name alone, then not that, then the volume only as a button (the wheel and the keys change it, too), then the time above the buttons. */
private class BarRoom(val episode: Boolean, val name: Boolean, val volume: Boolean, val oneRow: Boolean, val small: Boolean) {
    val button = if (oneRow) 50.dp else 44.dp
    val gap = if (oneRow) 6.dp else 0.dp
    val timeAbove = if (oneRow) 0.dp else 28.dp
}

private fun roomOf(width: Float): BarRoom {
    // (Beside the button for the small window.)
    val free = if (SmallWindow.isPossible) width - 60 else width
    return BarRoom(episode = width >= 1100, name = free >= 880, volume = free >= 800, oneRow = free >= 670, small = SmallWindow.isPossible && free >= 500)
}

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

@Composable
private fun BottomBar(
    player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, room: BarRoom, mpv: () -> MpvState, button: MutableState<Offset?>, onNext: (() -> Unit)?,
) {
    val ui = session.ui
    val live = session.live.live
    val length = ui.durationMs
    val timed = length > 0 && !live
    // While it is dragged the time is where the mouse is, not where the video is.
    val dragged = remember { mutableStateOf<Float?>(null) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxWidth().height(230.dp + room.timeAbove).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))))
        Column(
            // (A click between two buttons or just below them is none on the picture.)
            Modifier.fillMaxWidth().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }.padding(start = PageSide, end = PageSide, bottom = 22.dp).staysUnderMouse(controls),
        ) {
            if (timed) TimeBar(player, session, controls, length, dragged)
            if (timed && !room.oneRow) Clock(session, length, dragged, Modifier.height(room.timeAbove))
            // (The pictures of the buttons, not their edges, stand where the line begins and ends.)
            Row(Modifier.padding(top = if (timed) 6.dp else 0.dp).outwards(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(room.gap)) {
                BarButton(if (ui.playing) Ph.Pause else Ph.Play, if (ui.playing) "Pause" else "Play", room.button, onClick = session::togglePlay)
                if (!live) {
                    BarButton(Ph.Replay, "Back 10 seconds", room.button) { session.seekBy(-10_000) }
                    BarButton(Ph.Forward, "Forward 10 seconds", room.button) { session.seekBy(10_000) }
                    if (onNext != null) BarButton(Ph.Next, "Next episode", room.button, onClick = onNext)
                }
                val muted = mpv().muted
                BarButton(if (muted || mpv().volume == 0) Ph.VolumeOff else if (mpv().volume < 50) Ph.VolumeLow else Ph.Volume, if (muted) "Sound on" else "Sound off", room.button, onClick = player::toggleMuted)
                if (room.volume) {
                    val set = { part: Float -> player.setVolume((part * 100).roundToInt()) }
                    Bar(
                        { if (mpv().muted) 0f else mpv().volume / 100f }, "Volume", { "${(it * 100).roundToInt()}%" }, Modifier.padding(start = 4.dp, end = 22.dp).width(96.dp),
                        color = Palette.Text, thick = 4.dp, knob = false, onMove = set, onDone = set, onHeld = { controls.held = it },
                    )
                }
                if (live) LiveMark(Modifier.padding(horizontal = 6.dp))
                if (timed && room.oneRow) Clock(session, length, dragged, Modifier)
                if (room.name) Playing(session.request, room.episode, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                for (menu in BarMenu.entries) if (menu.isThere(session, mpv(), onNext != null)) MenuButton(menu, controls, button, room)
                if (room.small && !session.live.sound) BarButton(Ph.SmallWindow, "Picture in picture", room.button, onClick = player::toggleSmall)
                val full = player.fullScreen.on
                BarButton(if (full) Ph.FullScreenExit else Ph.FullScreen, if (full) "Leave full screen" else "Full screen", room.button, onClick = player.fullScreen::toggle)
            }
        }
    }
}

/** What plays, in the middle of the free space. */
@Composable
internal fun Playing(request: PlayRequest, episode: Boolean, modifier: Modifier) {
    val (name, of) = remember(request) { playing(request) }
    Row(modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
        Text(name, style = DeskText.Body.copy(fontWeight = FontWeight(650)), color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (episode && of != null) Text(of, style = DeskText.Strong, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    }
}

/** The name of what plays, and what it is of: "Big Buck Bunny" and "Blender Shorts, episode 2". */
internal fun playing(request: PlayRequest): Pair<String, String?> {
    val under = request.subtitle?.trim()?.takeIf { it.isNotEmpty() }
    val number = request.episode ?: return request.title to under
    val name = under?.substringAfter(" - ", "")?.trim()?.takeIf { it.isNotEmpty() } ?: return request.title to "Episode $number"
    val season = request.season
    return name to "${request.title}, ${if (season == null || season == 1) "" else if (season == 0) "specials, " else "season $season, "}episode $number"
}

/** In the place of the time, where there is none. */
@Composable
private fun LiveMark(modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(Palette.Rose, CircleShape))
        Text("Live", style = DeskText.Strong, color = Palette.Text, maxLines = 1)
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
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(clockText(now * 1000), style = Figures, color = Palette.Text, maxLines = 1, softWrap = false)
        Text(clockText(length), style = Figures, color = Faint, maxLines = 1, softWrap = false)
    }
}

private val Figures = DeskText.Strong.copy(fontFeatureSettings = "tnum")

/** A button with a menu: it tells [button] where it is while that is open, and has the focus again after it. */
@Composable
private fun MenuButton(menu: BarMenu, controls: ControlsWindow, button: MutableState<Offset?>, room: BarRoom) {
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
    val place = if (open) Modifier.onGloballyPositioned { button.value = it.boundsInRoot().center } else Modifier
    BarButton(if (open) menu.iconOn else menu.icon, menu.title, room.button, place.focusRequester(focus), open) { controls.open(if (open) null else menu) }
}
