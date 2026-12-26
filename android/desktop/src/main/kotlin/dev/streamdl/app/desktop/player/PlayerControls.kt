package dev.streamdl.app.desktop.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.PlayerMenuPanel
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
import kotlinx.coroutines.launch
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

private const val HIDE_AFTER_MS = 2500L

/** Not quite transparent: Windows gives a click on nothing at all to the window below. */
private val Glass = Color(0x01000000)

private val NoCursor = PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none"))

/** Everything over the video. Mouse: it shows them, a click pauses, two make it full screen, the wheel is the volume. */
@Composable
internal fun PlayerControls(video: Playback?, state: MpvState, mpv: Mpv?, fullScreen: FullScreen, error: String?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var touched by remember { mutableStateOf(0) }
    var idle by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<PlayerMenu?>(null) }
    val shown = !idle || state.paused || error != null || menu != null || !state.started
    LaunchedEffect(touched) {
        idle = false
        delay(HIDE_AFTER_MS)
        idle = true
    }
    // (Also after a menu took it.)
    LaunchedEffect(menu) { if (menu == null) focus.requestFocus() }

    fun volume(by: Int) {
        mpv?.setMuted(false)
        mpv?.setVolume(state.volume + by)
    }

    fun onKey(key: Key): Boolean {
        when (key) {
            Key.Escape -> if (menu != null) menu = null else if (fullScreen.on) fullScreen.leave() else onClose()
            Key.F, Key.F11 -> fullScreen.toggle()
            Key.Spacebar, Key.K -> video?.togglePlay()
            Key.DirectionLeft -> video?.seekBy(-10_000)
            Key.DirectionRight -> video?.seekBy(10_000)
            Key.DirectionUp -> volume(5)
            Key.DirectionDown -> volume(-5)
            Key.M -> mpv?.setMuted(!state.muted)
            else -> return false
        }
        touched++
        return true
    }

    Box(
        Modifier.fillMaxSize().background(if (state.started) Glass else Color.Black)
            .pointerHoverIcon(if (shown) PointerIcon.Default else NoCursor)
            .onPreviewKeyEvent { it.type == KeyEventType.KeyDown && (!it.isMetaPressed || it.key == Key.F && !it.isCtrlPressed) && onKey(it.key) }
            .focusRequester(focus).focusable()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Move) touched++
                }
            },
    ) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(video) { detectTapGestures(onDoubleTap = { fullScreen.toggle() }, onTap = { video?.togglePlay() }) }
                .pointerInput(mpv, state.volume) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().let { e -> if (e.type == PointerEventType.Scroll) volume(if (e.changes.first().scrollDelta.y > 0) -5 else 5) }
                    }
                },
        )
        if (error != null) {
            Problem(error, video, onRetry = { scope.launch { video?.retry() } }, Modifier.align(Alignment.Center))
        } else if (state.waiting) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Palette.Amber)
        }
        AnimatedVisibility(shown, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Control(Icons.AutoMirrored.Rounded.ArrowBack, "Close the player", onClose)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(video?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    video?.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        if (video != null && mpv != null) {
            AnimatedVisibility(shown && error == null, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                BottomBar(video, state, mpv, fullScreen, onMenu = { menu = it }, onVolume = { mpv.setMuted(false); mpv.setVolume(it) })
            }
            menu?.let { open ->
                PlayerMenuPanel(
                    open, video.menu(open, state),
                    onSubtitle = mpv::selectSubtitle, onAudio = mpv::selectAudio, onSpeed = video::chooseSpeed, onDismiss = { menu = null },
                    subtitleStyle = video.style, onSubtitleStyle = video::chooseStyle, styleBackground = false,
                )
            }
        }
    }
}

@Composable
private fun BottomBar(video: Playback, state: MpvState, mpv: Mpv, fullScreen: FullScreen, onMenu: (PlayerMenu) -> Unit, onVolume: (Int) -> Unit) {
    // While it is dragged the slider is where the mouse is, not where the video is.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val length = state.durationMs.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Spacer(Modifier.height(32.dp))
        Slider(
            value = dragged ?: (state.positionMs.toFloat() / length).coerceIn(0f, 1f),
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                dragged?.let { video.seekTo((it * length).toLong()) }
                dragged = null
            },
            enabled = state.durationMs > 0,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Control(if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (state.paused) "Play" else "Pause", video::togglePlay)
            Control(Icons.Rounded.Replay10, "Back 10 seconds") { video.seekBy(-10_000) }
            Control(Icons.Rounded.Forward10, "Forward 10 seconds") { video.seekBy(10_000) }
            Control(Icons.AutoMirrored.Rounded.VolumeUp, "Sound on or off") { mpv.setMuted(!state.muted) }
            Slider(if (state.muted) 0f else state.volume / 100f, onValueChange = { onVolume((it * 100).toInt()) }, modifier = Modifier.width(110.dp))
            Text(
                "${clock(dragged?.let { (it * length).toLong() } ?: state.positionMs)} / ${clock(state.durationMs)}",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Text, modifier = Modifier.padding(start = 12.dp),
            )
            Spacer(Modifier.weight(1f))
            Control(Icons.Rounded.Subtitles, "Subtitles") { onMenu(PlayerMenu.SUBTITLES) }
            Control(Icons.Rounded.Settings, "Playback settings") { onMenu(PlayerMenu.SETTINGS) }
            Control(if (fullScreen.on) FullScreenExit else FullScreenEnter, "Full screen", fullScreen::toggle)
        }
    }
}

@Composable
private fun Control(icon: ImageVector, name: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = name, tint = Palette.Text) }
}

@Composable
private fun Problem(message: String, video: Playback?, onRetry: () -> Unit, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(message, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
        if (video != null && video.canRetry) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onRetry) { Text("Try again") }
                OutlinedButton(onClick = video::otherStreams) { Text("Other streams") }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
