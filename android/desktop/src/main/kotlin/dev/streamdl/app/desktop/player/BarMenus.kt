package dev.streamdl.app.desktop.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.player.FAVORITES
import dev.streamdl.app.player.OTHER_LANGUAGES
import dev.streamdl.app.player.PlaybackSession
import dev.streamdl.app.player.PlayerMenu
import dev.streamdl.app.player.SubtitleSize
import dev.streamdl.app.player.SubtitleStyle
import dev.streamdl.app.player.SoundDelay
import dev.streamdl.app.player.delayText
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect

/** The menus of the bar, as their buttons stand in it. */
internal enum class BarMenu(val title: String, val icon: ImageVector, val iconOn: ImageVector) {
    Sound("Sound", Ph.Sound, Ph.SoundOn),
    Subtitles("Subtitles", Ph.Subtitles, Ph.SubtitlesOn),
    Settings("Settings", Ph.Settings, Ph.SettingsOn);

    /** Whether it has anything to offer. [next]: there is an episode after this one. */
    fun isThere(session: PlaybackSession, mpv: MpvState, next: Boolean): Boolean = when (this) {
        Sound -> mpv.tracks.any { it.kind == "audio" }
        Subtitles -> !session.live.sound
        Settings -> !session.live.live || !session.live.sound || next || session.request.stream != null
    }
}

/** "0.5", "1", "1.25". */
internal fun speedText(speed: Float): String = if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()

private val Chosen = Color(0x1FF3F2EF)
private val Hair = Color(0x1AF3F2EF)

/** The ground of what lies on the picture. (The shadow is Skia's own: the one of Compose is cut off before it ends, and on a bright sky that is a line.) */
internal fun Modifier.popup(): Modifier = drawWithCache {
    val round = 12.dp.toPx()
    val shadow = Paint().apply {
        color = Color.Black.copy(alpha = 0.6f).toArgb()
        maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, 30.dp.toPx())
    }
    val place = RRect.makeXYWH(0f, 18.dp.toPx(), size.width, size.height, round)
    onDrawBehind { drawContext.canvas.nativeCanvas.drawRRect(place, shadow) }
}.clip(RoundedCornerShape(12.dp)).background(Palette.Night.copy(alpha = 0.97f))

/** The menu that is open. [button]: the middle of its button, out of which it grows; [above]: where the bar ends, from the bottom of the window. [next]: there is an episode after this one. */
@Composable
internal fun OpenMenu(menu: BarMenu, button: () -> Offset?, above: Dp, player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, next: Boolean) = key(menu) {
    MenuBox(menu, button, above, controls) { first ->
        when (menu) {
            BarMenu.Subtitles -> Subtitles(player, session, controls, first)
            BarMenu.Sound -> Sounds(player, session, controls, first)
            BarMenu.Settings -> Settings(player, session, first, next)
        }
    }
}

@Composable
private fun MenuBox(menu: BarMenu, button: () -> Offset?, above: Dp, controls: ControlsWindow, content: @Composable (FocusRequester) -> Unit) {
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    val first = remember { FocusRequester() }
    val grown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (controls.openedByKey) input.requestInputMode(InputMode.Keyboard)
        snapshotFlow(button).first { it != null }
        withFrameNanos { }
        runCatching { first.requestFocus() }
        grown.animateTo(1f, tween(140))
    }
    Box(
        Modifier
            .layout { measurable, room ->
                val edge = 12.dp.roundToPx()
                val bar = above.roundToPx()
                val box = measurable.measure(Constraints(maxWidth = (room.maxWidth - 2 * edge).coerceAtLeast(0), maxHeight = (room.maxHeight - edge - bar).coerceAtLeast(0)))
                val x = (room.maxWidth - PageSide.roundToPx() - box.width).coerceAtLeast(edge)
                val y = room.maxHeight - bar - box.height
                layout(room.maxWidth, room.maxHeight) {
                    val origin = button()?.let { TransformOrigin((it.x - x) / box.width.coerceAtLeast(1), (it.y - y) / box.height.coerceAtLeast(1)) } ?: TransformOrigin.Center
                    box.placeWithLayer(x, y) {
                        alpha = grown.value
                        scaleX = 0.92f + 0.08f * grown.value
                        scaleY = scaleX
                        transformOrigin = origin
                    }
                }
            }
            .popup()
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
                val to = when (event.key) {
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    else -> null
                }
                if (to != null || event.key == Key.Tab) input.requestInputMode(InputMode.Keyboard)
                if (to != null && event.type == KeyEventType.KeyDown) focus.moveFocus(to)
                to != null
            }
            .focusProperties { onExit = { if (controls.open == menu) cancelFocusChange() } }
            .focusGroup(),
    ) { content(first) }
}

// ---- Subtitles -----------------------------------------------------------------------------------

private val MostHeight = 562.dp

@Composable
private fun Subtitles(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, first: FocusRequester) {
    val (now, read) = lines(player) { session.subtitleGroups() to session.engine.currentSubtitle() }
    val (groups, shown) = now
    val group = groups.firstOrNull { it.versions.any { version -> version.id == shown } }
    fun choose(id: Int) {
        session.chooseSubtitle(id)
        read()
    }
    val languages: @Composable (Modifier) -> Unit = { modifier ->
        val chosen = remember { FocusRequester() }
        MenuList(modifier, chosen) {
            fun Modifier.starts(on: Boolean) = if (on) focusRequester(first).focusRequester(chosen) else this
            Line("Off", Modifier.starts(group == null), on = group == null) { choose(-1) }
            Rule()
            val (favorites, others) = groups.partition { it.own }
            val parted = favorites.isNotEmpty() && others.isNotEmpty()
            for (part in listOf(favorites, others)) {
                if (parted) key(part === favorites) { Part(if (part === favorites) FAVORITES else OTHER_LANGUAGES) }
                for (one in part) key(one.language) {
                    Line(one.language, Modifier.starts(one === group), on = one === group, count = one.versions.size) { if (one !== group) choose(one.usual.id) }
                }
            }
        }
    }
    val versions: @Composable (Modifier) -> Unit = { modifier ->
        val chosen = remember { FocusRequester() }
        MenuList(modifier, chosen) {
            for (version in group?.versions.orEmpty()) key(version.id) {
                val on = version.id == shown
                Line(version.name, if (on) Modifier.focusRequester(chosen) else Modifier, version.detail, on, check = true) { choose(version.id) }
            }
        }
    }
    val look: @Composable (Modifier) -> Unit = { modifier -> Column(modifier.padding(horizontal = 24.dp, vertical = 8.dp)) { SubtitleLook(player, session, controls) } }
    if (windowDp().width >= 720) Row(Modifier.width(864.dp).heightIn(max = MostHeight).height(IntrinsicSize.Max)) {
        languages(Modifier.weight(264f).fillMaxHeight())
        versions(Modifier.weight(290f).fillMaxHeight().hairAtStart())
        look(Modifier.weight(310f).fillMaxHeight().hairAtStart().verticalScroll(rememberScrollState()))
    } else Column(Modifier.width(554.dp)) {
        Row(Modifier.weight(1f, fill = false).heightIn(max = 320.dp).height(IntrinsicSize.Max)) {
            languages(Modifier.weight(264f).fillMaxHeight())
            versions(Modifier.weight(290f).fillMaxHeight().hairAtStart())
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hair))
        look(Modifier)
    }
}

private fun Modifier.hairAtStart() = drawBehind { drawRect(Hair, size = Size(1.dp.toPx(), size.height)) }.padding(start = 1.dp)

@Composable
private fun SubtitleLook(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow) {
    var style by remember { mutableStateOf(session.prefs.subtitleStyle) }
    fun change(to: SubtitleStyle) {
        style = to
        player.setStyle(to)
    }
    val sizes = SubtitleSize.entries
    Stepper("Size", "${(style.size.scale * 100).roundToInt()}%", less = style.size != sizes.first(), more = style.size != sizes.last()) {
        sizes.getOrNull(style.size.ordinal + it)?.let { size -> change(style.copy(size = size)) }
    }
    Stepper("Delay", delayText(controls.subtitleDelayMs)) { controls.delaySubtitles(controls.subtitleDelayMs + it * DELAY_STEP_MS) }
    Stepper("Height", "${controls.subtitleHeight}%", less = controls.subtitleHeight > 0, more = controls.subtitleHeight < ControlsWindow.MOST_HEIGHT) { controls.moveSubtitles(controls.subtitleHeight + it) }
    Switch("Dark background", style.background) { change(style.copy(background = it)) }
}

private const val DELAY_STEP_MS = 100

// ---- Sound and settings --------------------------------------------------------------------------

@Composable
private fun Sounds(player: DesktopPlayer, session: PlaybackSession, controls: ControlsWindow, first: FocusRequester) {
    val (tracks, read) = lines(player) { session.menuContent(PlayerMenu.SETTINGS).audio }
    MenuList(Modifier.width(290.dp).heightIn(max = MostHeight), first) {
        val start = tracks.firstOrNull { it.selected } ?: tracks.firstOrNull()
        for (track in tracks) key(track.id) {
            Line(track.title, if (track === start) Modifier.focusRequester(first) else Modifier, track.detail, track.selected, check = true) {
                session.chooseAudio(track.id)
                read()
            }
        }
        Rule()
        val delay = SoundDelay(controls.soundDelayMs, controls::delaySound)
        Box(Modifier.padding(horizontal = 14.dp)) { Stepper("Delay", delay.words, less = delay.less, more = delay.more, room = 78.dp, change = delay::by) }
    }
}

@Composable
private fun Settings(player: DesktopPlayer, session: PlaybackSession, first: FocusRequester, next: Boolean) {
    val timed = !session.live.live
    val seen = !session.live.sound
    Column(Modifier.width(540.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 10.dp)) {
        if (timed) {
            var speed by remember { mutableStateOf(session.speed) }
            Pick("Speed", PlaybackSession.SPEEDS, speed, ::speedText, first) {
                speed = it
                session.chooseSpeed(it)
            }
        }
        if (seen) {
            var fill by remember { mutableStateOf(session.prefs.fillScreen) }
            Pick("Picture", listOf(false, true), fill, { if (it) "Fill the screen" else "Whole" }, first.takeIf { !timed }) {
                fill = it
                player.setFill(it)
            }
        }
        if (next) {
            var autoplay by remember { mutableStateOf(session.prefs.autoplayNext) }
            Switch("Play the next episode by itself", autoplay, if (timed || seen) Modifier else Modifier.focusRequester(first)) {
                autoplay = it
                session.prefs.autoplayNext = it
            }
        }
        if (session.request.stream != null) SettingRow("Other streams", (if (timed || seen || next) Modifier else Modifier.focusRequester(first)).pressRow(Role.Button, session::otherStreams)) {
            Icon(Ph.Right, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(20.dp))
        }
    }
}

// ---- What they are made of -----------------------------------------------------------------------

/** What [read] says, asked again when mpv lists other tracks, and now and then: those of the addons come later. The second asks at once. */
@Composable
private fun <T> lines(player: DesktopPlayer, read: () -> T): Pair<T, () -> Unit> {
    val state by player.mpv.state.collectAsState()
    var value by remember { mutableStateOf(read()) }
    LaunchedEffect(state.tracks) {
        while (true) {
            value = read()
            delay(1000)
        }
    }
    return value to { value = read() }
}

/** Lines below each other. From the side the keys come to the one that is [chosen]. */
@Composable
private fun MenuList(modifier: Modifier, chosen: FocusRequester, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Column(
        modifier
            .focusProperties {
                onEnter = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) runCatching { chosen.requestFocus() } }
                onExit = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange() }
            }
            .focusGroup().scrolls(scroll).verticalScroll(scroll).padding(12.dp),
        content = content,
    )
}

@Composable
private fun Rule() = Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().height(1.dp).background(Hair))

/** What the lines below it are. */
@Composable
private fun Part(name: String) = Text(name, Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp).semantics { heading() }, style = DeskText.Small, color = Dim, maxLines = 1)

/** One of several of which one is chosen. [count]: how many there are of it. */
@Composable
private fun Line(text: String, modifier: Modifier = Modifier, detail: String? = null, on: Boolean, count: Int = 1, check: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = if (detail == null) 42.dp else 56.dp).handOverLink().press(7.dp, role = Role.RadioButton, onClick = onClick).background(if (on) Chosen else Color.Transparent)
            .semantics { selected = on }.padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text, style = if (on) DeskText.Body.copy(fontWeight = FontWeight.SemiBold) else DeskText.Body, color = Palette.Text, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = DeskText.Small, color = Dim, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        if (count > 1) Text("$count", style = DeskText.Small, color = Faint, maxLines = 1, softWrap = false)
        if (check && on) Icon(BoldIcons.Check, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SettingRow(name: String, modifier: Modifier = Modifier, value: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().height(54.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        value()
    }
}

/** A whole row to click: its light reaches a little further than its text. */
@Composable
private fun Modifier.pressRow(role: Role, onClick: () -> Unit) = outwards(12.dp).handOverLink().press(8.dp, role = role, onClick = onClick).padding(horizontal = 12.dp)

@Composable
private fun Switch(name: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    SettingRow(name, modifier.pressRow(Role.Switch) { onChange(!on) }.semantics { toggleableState = ToggleableState(on) }) {
        Box(Modifier.size(44.dp, 26.dp).background(if (on) Palette.Text else Palette.Text.copy(alpha = 0.19f), CircleShape)) {
            Box(Modifier.offset(x = if (on) 21.dp else 3.dp, y = 3.dp).size(20.dp).background(if (on) Palette.Ink else Palette.Text, CircleShape))
        }
    }
}

/** All there is to choose from, beside each other. [first]: gets the focus of the chosen one. */
@Composable
private fun <T> Pick(name: String, all: List<T>, now: T, words: (T) -> String, first: FocusRequester?, onChoose: (T) -> Unit) {
    SettingRow(name) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (one in all) {
                val on = one == now
                Text(
                    words(one), style = DeskText.Body.copy(fontWeight = if (on) FontWeight(650) else FontWeight.Medium), color = if (on) Palette.Ink else Dim, maxLines = 1, softWrap = false,
                    modifier = (if (on && first != null) Modifier.focusRequester(first) else Modifier).handOverLink().press(7.dp, role = Role.RadioButton) { onChoose(one) }
                        .background(if (on) Palette.Text else Color.Transparent).semantics { selected = on }.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** A value with a button for less and one for more. [change] gets -1 or 1. */
@Composable
private fun Stepper(name: String, value: String, less: Boolean = true, more: Boolean = true, room: Dp = 62.dp, change: (Int) -> Unit) {
    SettingRow(name) {
        // (The picture of the last button, not its edge, stands at the end of the row.)
        Row(Modifier.offset(x = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            StepButton(BoldIcons.Less, "$name, less", less) { change(-1) }
            Text(value, style = DeskText.Strong.copy(fontFeatureSettings = "tnum"), color = Palette.Text, maxLines = 1, softWrap = false, textAlign = TextAlign.Center, modifier = Modifier.width(room))
            StepButton(BoldIcons.More, "$name, more", more) { change(1) }
        }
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
    // (Not switched off at the end of its way: the focus of the keys would be lost.)
    Box(
        Modifier.size(38.dp).handOverLink().press(8.dp, source = source) { if (!went && enabled) step() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = name, tint = if (enabled) Palette.Text else Palette.Text.copy(alpha = 0.33f), modifier = Modifier.size(18.dp)) }
}
