package dev.streamdl.app.desktop.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.player.MenuChoice
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.PlayerMenuContent
import dev.streamdl.app.player.SubtitleSize
import dev.streamdl.app.player.SubtitleStyle
import dev.streamdl.app.ui.desk.DeskLight
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Remove
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToInt

/** The menus of the bar. [of]: the menu of the other players it is a part of. */
internal enum class BarMenu(val title: String, val of: PlayerMenu) {
    Subtitles("Subtitles", PlayerMenu.SUBTITLES),
    Sound("Audio", PlayerMenu.SETTINGS),
    Speed("Speed", PlayerMenu.SETTINGS),
    More("Settings", PlayerMenu.SETTINGS),
}

/** "1×", "1.25×". */
internal fun speedText(speed: Float): String = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"

/** "0.0 s", "-1.5 s". */
internal fun delayText(ms: Int): String = "${if (ms < 0) "-" else ""}${abs(ms) / 1000}.${abs(ms) % 1000 / 100} s"

/** The menu that is open. [button]: where its button is; [lift]: how far above that it ends. [next]: there is an episode after this one. */
@Composable
internal fun OpenMenu(
    menu: BarMenu, button: () -> Rect?, lift: Dp, player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, speed: MutableState<Float>, next: Boolean,
) {
    MenuBox(menu, button, lift, controls) { first ->
        when (menu) {
            BarMenu.Subtitles -> Subtitles(player, session, controls, first)
            BarMenu.Sound -> Tracks(menu, player, session, first, choose = session::chooseAudio) { it.audio }
            BarMenu.Speed -> Choices(PlaybackSession.SPEEDS.mapIndexed { index, one -> MenuChoice(index, speedText(one), null, one == speed.value) }, first) {
                speed.value = PlaybackSession.SPEEDS[it]
                session.chooseSpeed(speed.value)
            }
            BarMenu.More -> Column(Modifier.padding(6.dp)) {
                val others = session.request.stream != null
                if (others) Line("Other streams", Modifier.focusRequester(first), onClick = session::otherStreams)
                if (next) {
                    var autoplay by remember { mutableStateOf(session.prefs.autoplayNext) }
                    Line("Play next episode automatically", if (others) Modifier else Modifier.focusRequester(first), checked = autoplay, role = Role.Checkbox) {
                        autoplay = !autoplay
                        session.prefs.autoplayNext = autoplay
                    }
                }
            }
        }
    }
}

/** Whether [BarMenu.More] has anything to offer. */
internal fun hasMore(session: PlaybackSession, next: Boolean): Boolean = session.request.stream != null || next

@Composable
private fun MenuBox(menu: BarMenu, button: () -> Rect?, lift: Dp, controls: ControlsWindow, content: @Composable (FocusRequester) -> Unit) {
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    val first = remember(menu) { FocusRequester() }
    LaunchedEffect(menu) {
        if (controls.openedByKey) input.requestInputMode(InputMode.Keyboard)
        snapshotFlow(button).first { it != null }
        withFrameNanos { }
        first.requestFocus()
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .layout { measurable, room ->
                val edge = 12.dp.roundToPx()
                val at = button()
                val bottom = if (at == null) room.maxHeight else at.top.roundToInt() - lift.roundToPx()
                val box = measurable.measure(Constraints(maxWidth = (room.maxWidth - 2 * edge).coerceAtLeast(0), maxHeight = (bottom - edge).coerceAtLeast(0)))
                layout(room.maxWidth, room.maxHeight) {
                    if (at != null) {
                        val x = at.right.roundToInt() + 6.dp.roundToPx() - box.width
                        box.place(x.coerceIn(edge, maxOf(edge, room.maxWidth - box.width - edge)), bottom - box.height)
                    }
                }
            }
            .shadow(14.dp, shape).background(Palette.Night.copy(alpha = 0.96f))
            .semantics { paneTitle = menu.title }
            // What is done in here is not done to the picture. (Not the moves: a click during which the mouse trembles would be none.)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press || event.type == PointerEventType.Scroll) event.changes.forEach { it.consume() }
                    }
                }
            }
            .onPreviewKeyEvent { event ->
                val down = event.type == KeyEventType.KeyDown
                when (event.key) {
                    Key.DirectionUp, Key.DirectionDown, Key.Tab -> {
                        input.requestInputMode(InputMode.Keyboard)
                        // (Tab moves by itself.)
                        if (down && event.key != Key.Tab) focus.moveFocus(if (event.key == Key.DirectionDown) FocusDirection.Next else FocusDirection.Previous)
                        event.key != Key.Tab
                    }
                    else -> false
                }
            }
            .focusProperties { onExit = { if (controls.open == menu) cancelFocusChange() } }
            .focusGroup()
            .widthIn(min = 120.dp, max = 380.dp).width(IntrinsicSize.Max),
    ) { content(first) }
}

@Composable
private fun Subtitles(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, first: FocusRequester) {
    var style by remember { mutableStateOf(session.prefs.subtitleStyle) }
    fun change(to: SubtitleStyle) {
        style = to
        player.setStyle(to)
    }
    Column {
        Tracks(BarMenu.Subtitles, player, session, first, Modifier.weight(1f, fill = false), choose = session::chooseSubtitle) { it.subtitles }
        Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(1.dp).background(Palette.Line))
        Column(Modifier.padding(6.dp)) {
            val sizes = SubtitleSize.entries
            Stepper("Size", "${(style.size.scale * 100).roundToInt()}%", less = style.size != sizes.first(), more = style.size != sizes.last()) {
                sizes.getOrNull(style.size.ordinal + it)?.let { size -> change(style.copy(size = size)) }
            }
            Stepper("Delay", delayText(controls.subtitleDelayMs)) { controls.delaySubtitles(controls.subtitleDelayMs + it * DELAY_STEP_MS) }
            Line("Background", checked = style.background, role = Role.Checkbox) { change(style.copy(background = !style.background)) }
        }
    }
}

private const val DELAY_STEP_MS = 100

/** The tracks of the video, read again when mpv lists others, when one was chosen, and now and then: those of the addons come later. */
@Composable
private fun Tracks(
    menu: BarMenu, player: DesktopPlayer, session: PlaybackSession, first: FocusRequester, modifier: Modifier = Modifier,
    choose: (Int) -> Unit, of: (PlayerMenuContent) -> List<MenuChoice>,
) {
    val state by player.mpv.state.collectAsState()
    var lines by remember { mutableStateOf(of(session.menuContent(menu.of))) }
    // (The language chosen last comes first: only when it is opened again, or the lines would jump under the mouse.)
    fun read(): List<MenuChoice> {
        val places = lines.withIndex().associate { (place, line) -> line.id to place }
        return of(session.menuContent(menu.of)).sortedBy { places[it.id] ?: Int.MAX_VALUE }
    }
    LaunchedEffect(state.tracks) {
        while (true) {
            lines = read()
            delay(1000)
        }
    }
    Choices(lines, first, modifier) {
        choose(it)
        lines = read()
    }
}

/** Lines of which one is chosen. [first] is the one that has the focus at the beginning. */
@Composable
private fun Choices(lines: List<MenuChoice>, first: FocusRequester, modifier: Modifier = Modifier, onChoose: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val start = remember { lines.firstOrNull { it.selected }?.id ?: lines.firstOrNull()?.id }
    Column(modifier.scrolls(scroll).verticalScroll(scroll).padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = if (scroll.maxValue in 1 until Int.MAX_VALUE) 14.dp else 6.dp)) {
        for (line in lines) key(line.id) {
            Line(
                line.title, if (line.id == start) Modifier.focusRequester(first) else Modifier, line.detail?.replace(" · ", "   "),
                checked = line.selected, role = Role.RadioButton,
            ) { onChoose(line.id) }
        }
    }
}

/** One line of a menu. [checked] null: it is nothing that is on or off. */
@Composable
private fun Line(text: String, modifier: Modifier = Modifier, detail: String? = null, checked: Boolean? = null, role: Role = Role.Button, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 34.dp).handOverLink().press(round = 6.dp, role = role, onClick = onClick)
            .then(if (checked == null) Modifier else Modifier.semantics { selected = checked }).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = DeskText.Body, color = Palette.Text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        Text(detail.orEmpty(), style = DeskText.Under, color = Palette.TextFaint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (checked != null) Box(Modifier.size(18.dp)) { if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = Palette.Amber, modifier = Modifier.size(18.dp)) }
    }
}

/** A value with a button for less and one for more; for the keys it is one thing, and left and right change it. [change] gets -1 or 1. */
@Composable
private fun Stepper(name: String, value: String, less: Boolean = true, more: Boolean = true, change: (Int) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val input = LocalInputModeManager.current
    Row(
        Modifier.fillMaxWidth().height(34.dp)
            .onKeyEvent { event ->
                val by = if (event.key == Key.DirectionLeft) -1 else if (event.key == Key.DirectionRight) 1 else return@onKeyEvent false
                if (event.type == KeyEventType.KeyDown && (if (by < 0) less else more)) {
                    input.requestInputMode(InputMode.Keyboard)
                    change(by)
                }
                true
            }
            .clip(RoundedCornerShape(6.dp)).indication(source, DeskLight(6.dp)).focusable(interactionSource = source)
            .semantics(mergeDescendants = false) { stateDescription = value }.padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = DeskText.Body, color = Palette.Text, maxLines = 1, modifier = Modifier.weight(1f).padding(end = 24.dp))
        StepButton(Icons.Rounded.Remove, "$name, less", less) { change(-1) }
        Text(value, style = DeskText.Figures, color = Palette.TextDim, maxLines = 1, softWrap = false, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 58.dp))
        StepButton(Icons.Rounded.Add, "$name, more", more) { change(1) }
    }
}

/** Held down it goes on by itself. */
@Composable
private fun StepButton(icon: ImageVector, name: String, enabled: Boolean, onStep: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    var went by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        went = false
        if (!pressed) return@LaunchedEffect
        delay(400)
        while (true) {
            went = true
            step()
            delay(70)
        }
    }
    Box(
        Modifier.focusProperties { canFocus = false }.size(28.dp).handOverLink().press(round = 6.dp, enabled = enabled, source = source) { if (!went) step() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = name, tint = if (enabled) Palette.Text else Palette.Text.copy(alpha = 0.33f), modifier = Modifier.size(18.dp)) }
}
