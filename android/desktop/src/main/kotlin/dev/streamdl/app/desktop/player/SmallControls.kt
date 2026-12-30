package dev.streamdl.app.desktop.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.desktop.SmallPlace
import dev.streamdl.app.desktop.mac.MacApp
import dev.streamdl.app.player.NextUpLayer
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay
import java.awt.Cursor

/** Everything over the picture while it is in the small window. What it has to say is one line, and a question waits for the large one. */
@Composable
internal fun SmallControls(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow) {
    val ui = session.ui
    val nextUp = player.episodes.nextUp
    val next by nextUp.state.collectAsState()
    val mpv = player.mpv.state.collectAsState()
    val missing by remember { derivedStateOf { mpv.value.missing } }
    val error = missing ?: ui.error
    // (The window goes with the mouse: for a button that would be a click.)
    fun click(action: () -> Unit): () -> Unit = { if (!player.small.moved) action() }
    Box(Modifier.fillMaxSize().clip(Round).background(if (error == null) Glass else Palette.Ink).mouse(player)) {
        if (error != null) {
            Text(
                error, style = DeskText.Small, color = Palette.Text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
            )
        }
        val fade = tween<Float>(200)
        AnimatedVisibility(controls.shown || error != null, enter = fadeIn(fade), exit = fadeOut(fade)) {
            Box(Modifier.fillMaxSize().background(if (error == null) Shade else Color.Transparent)) {
                SquareButton(Ph.Close, "Close", Modifier.align(Alignment.TopStart).padding(6.dp), size = 36.dp, iconSize = 20.dp, onClick = click(player::close))
                SquareButton(Ph.SmallWindow, "Leave picture in picture", Modifier.align(Alignment.TopEnd).padding(6.dp), size = 36.dp, iconSize = 20.dp, onClick = click { player.small.leave() })
                if (error == null && !ui.waiting && !ui.over) {
                    SquareButton(
                        if (ui.playing) Ph.Pause else Ph.Play, if (ui.playing) "Pause" else "Play", Modifier.align(Alignment.Center), size = 56.dp, iconSize = 36.dp,
                        onClick = click(session::togglePlay),
                    )
                    if (ui.durationMs > 0 && !session.live.live) Progress(session, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        if (error == null) {
            if (ui.waiting || ui.buffering) Wait(Modifier.align(Alignment.Center), atOnce = ui.waiting)
            NextUpLayer(next, nextUp, small = true)
        }
        Corners()
    }
}

/** As the window of the system. */
private val Round = if (Os.current == Os.MAC) RoundedCornerShape(MacApp.CORNER.dp) else RectangleShape
private val Shade = Color.Black.copy(alpha = 0.4f)

/** How far the film is. It is no bar to pull at: the mouse moves the window here. */
@Composable
private fun Progress(session: PlaybackSession, modifier: Modifier) {
    val now by remember { derivedStateOf { session.ui.positionMs / 1000 * 1000 } }
    Box(
        modifier.fillMaxWidth().height(3.dp).drawBehind {
            drawRect(Palette.Text.copy(alpha = 0.25f))
            drawRect(Palette.Lamp, size = Size(size.width * (now.toFloat() / session.ui.durationMs).coerceIn(0f, 1f), size.height))
        },
    )
}

@Composable
private fun Wait(modifier: Modifier, atOnce: Boolean) {
    var long by remember { mutableStateOf(atOnce) }
    LaunchedEffect(Unit) {
        delay(400)
        long = true
    }
    if (long) CircularProgressIndicator(modifier.size(32.dp), color = Palette.Text, strokeWidth = 3.dp)
}

/** Where the window can be pulled larger the mouse says so. */
@Composable
private fun Corners() = Box(Modifier.fillMaxSize()) {
    for ((corner, cursor) in CORNERS) Box(Modifier.align(corner).size(SmallPlace.GRIP.dp).pointerHoverIcon(PointerIcon(Cursor(cursor))))
}

private val CORNERS = listOf(
    Alignment.TopStart to Cursor.NW_RESIZE_CURSOR, Alignment.TopEnd to Cursor.NE_RESIZE_CURSOR,
    Alignment.BottomStart to Cursor.SW_RESIZE_CURSOR, Alignment.BottomEnd to Cursor.SE_RESIZE_CURSOR,
)

private fun Modifier.mouse(player: DesktopPlayer): Modifier = this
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
                if (event.type == PointerEventType.Scroll) player.onWheel(event.changes.first().scrollDelta.y.toDouble())
            }
        }
    }
