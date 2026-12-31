package dev.streamdl.app.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Remove
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The player's own menus, opened by the buttons of its controls. (On a television and a computer the sound is in the settings.) */
enum class PlayerMenu { SUBTITLES, AUDIO, SETTINGS }

/**
 * One line of a track menu. [id] is what the activity knows the choice by (-1: "Off" or
 * "Auto"); [detail] is a second, dimmer line; [format] is how the track is packed ("E-AC3").
 */
data class MenuChoice(val id: Int, val title: String, val detail: String?, val selected: Boolean, val format: String? = null)

/** What an open menu lists; filled by the activity when the menu is opened. */
data class PlayerMenuContent(
    val audio: List<MenuChoice> = emptyList(),
    val speeds: List<Float> = emptyList(),
    val speed: Float = 1f,
    /** The subtitles by language, and the one that is shown (-1: none). */
    val languages: List<SubtitleGroup> = emptyList(),
    val subtitle: Int = -1,
)

/** What can be changed about the subtitles that are shown. Null: not here. */
class SubtitleLook(
    val style: SubtitleStyle,
    val onStyle: (SubtitleStyle) -> Unit,
    /** The player can draw a dark box behind the text. */
    val background: Boolean,
    val delayMs: Int,
    val onDelay: (Int) -> Unit,
    /** In percent of the picture ([PlayerPrefs.subtitleHeight]). */
    val height: Int? = null,
    val onHeight: (Int) -> Unit = {},
)

/** How much later than the picture the sound comes, in ms; below 0: earlier. */
class SoundDelay(val ms: Int, val onChange: (Int) -> Unit) {
    /** One step more or less. */
    fun by(step: Int) = onChange((ms + step * STEP_MS).coerceIn(-MOST_MS, MOST_MS))

    val less get() = ms > -MOST_MS
    val more get() = ms < MOST_MS
    val words get() = "$ms ms"

    companion object {
        const val STEP_MS = 50
        const val MOST_MS = 2000
    }
}

/**
 * The open menu: a sheet from below, over the video and its controls. It is part of the player's own window, so that the
 * system bars stay away. [onCovers]: how many pixels of the screen it covers from below.
 */
@Composable
fun BoxScope.PlayerMenuPanel(
    menu: PlayerMenu,
    content: PlayerMenuContent,
    look: SubtitleLook,
    onSubtitle: (Int) -> Unit,
    onAudio: (Int) -> Unit,
    onSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
    onCovers: (Int) -> Unit = {},
    /** The settings menu's last line, "Open in another app". Null: not offered. */
    otherPlayer: String? = null,
    onOtherPlayer: () -> Unit = {},
    soundDelay: SoundDelay? = null,
) = when (menu) {
    PlayerMenu.SUBTITLES -> PlayerSheet("Subtitles", 960.dp, fixed = true, onDismiss, onCovers) { wide, _ -> SubtitleSheet(content, look, wide, onSubtitle) }
    PlayerMenu.AUDIO -> PlayerSheet("Audio", 600.dp, fixed = false, onDismiss, onCovers) { _, close ->
        LazyColumn(
            Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup(), rememberLazyListState(content.audio.indexOfFirst { it.selected }.let { if (it < 4) 0 else it - 1 }),
            contentPadding = PaddingValues(bottom = if (soundDelay == null) 16.dp else 0.dp),
        ) {
            items(content.audio, key = { it.id }) { choice ->
                SheetRow(choice.title, choice.selected, first = choice === content.audio.first(), choice.detail, choice.format) {
                    onAudio(choice.id)
                    close()
                }
            }
        }
        if (soundDelay != null) Box(Modifier.fillMaxWidth().lineAbove().padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Stepper("Delay", soundDelay.words, Modifier.widthIn(max = 280.dp), less = soundDelay.less, more = soundDelay.more, onStep = soundDelay::by)
        }
    }
    PlayerMenu.SETTINGS -> PlayerSheet(if (content.speeds.isNotEmpty()) "Speed" else "Player", 600.dp, fixed = false, onDismiss, onCovers) { _, close ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (content.speeds.isNotEmpty()) Speeds(content.speeds, content.speed) {
                onSpeed(it)
                close()
            }
            if (otherPlayer != null) SheetRow(otherPlayer, on = null, first = true, onClick = onOtherPlayer)
        }
    }
}

// ---- The sheet -----------------------------------------------------------------------------------

/** [most]: how wide it gets. [fixed]: as high as it may be from the beginning, so that nothing jumps when its lists change. */
@Composable
private fun BoxScope.PlayerSheet(
    title: String, most: Dp, fixed: Boolean, onDismiss: () -> Unit, onCovers: (Int) -> Unit, content: @Composable ColumnScope.(wide: Boolean, close: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // How much of it is still below the screen.
    val below = remember { Animatable(1f) }
    var high by remember { mutableFloatStateOf(1f) }
    var leaves by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismiss)
    fun close() {
        if (leaves) return
        leaves = true
        scope.launch {
            below.animateTo(1f, tween(180))
            dismiss()
        }
    }
    LaunchedEffect(Unit) { below.animateTo(0f, tween(260, easing = FastOutSlowInEasing)) }
    MenuBackHandler(onBack = ::close)
    Box(
        Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.5f * (1 - below.value)) }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close the menu", onClick = ::close),
    )
    BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), contentAlignment = Alignment.BottomCenter) {
        val wide = maxWidth >= 600.dp
        val room = if (wide) minOf(maxHeight * 0.84f, 460.dp) else maxHeight * 0.66f
        Column(
            Modifier.widthIn(max = most).fillMaxWidth().then(if (fixed) Modifier.height(room) else Modifier.heightIn(max = room))
                .onSizeChanged {
                    high = it.height.toFloat().coerceAtLeast(1f)
                    onCovers(it.height)
                }
                .graphicsLayer { translationY = below.value * size.height }
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Palette.Slate)
                // (A tap between its lines is none on what lies behind it.)
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { paneTitle = title }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        ) {
            val pull = rememberDraggableState { by -> scope.launch { below.snapTo((below.value + by / high).coerceIn(0f, 1f)) } }
            Column(
                Modifier.fillMaxWidth().draggable(pull, Orientation.Vertical, onDragStopped = { speed ->
                    if (below.value > 0.25f || speed > 1200f) close() else below.animateTo(0f, tween(160))
                }),
            ) {
                Box(Modifier.padding(top = 10.dp).align(Alignment.CenterHorizontally).size(36.dp, 4.dp).background(Palette.Outline, CircleShape))
                Text(title, Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp), color = Palette.Text, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), maxLines = 1)
            }
            content(wide, ::close)
        }
    }
}

private fun Modifier.lineAbove() = drawBehind { drawRect(Palette.Line, Offset.Zero, size.copy(height = 1.dp.toPx())) }

/** One of several of which one is chosen; [on] null: something to do. */
@Composable
private fun SheetRow(title: String, on: Boolean?, first: Boolean, detail: String? = null, format: String? = null, inset: Dp = 24.dp, check: Boolean = true, onClick: () -> Unit) {
    val chosen = on == true
    Row(
        Modifier.fillMaxWidth().then(if (first) Modifier else Modifier.lineAbove())
            .then(if (on != null) Modifier.selectable(chosen, role = Role.RadioButton, onClick = onClick) else Modifier.clickable(role = Role.Button, onClick = onClick))
            .heightIn(min = 52.dp).padding(start = inset, end = 16.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, Modifier.weight(1f, fill = false), color = if (chosen) Palette.Amber else Palette.Text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (format != null) Text(format, Modifier.background(Palette.SlateHigh, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp), color = Palette.TextDim, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            if (!detail.isNullOrBlank()) Text(detail, color = Palette.TextDim, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (chosen && check) Icon(Icons.Rounded.Check, contentDescription = null, Modifier.size(22.dp), tint = Palette.Amber)
    }
}

/** What the lines below it are. */
@Composable
private fun PartName(name: String) = Text(
    name, Modifier.fillMaxWidth().lineAbove().padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    color = Palette.TextDim, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
)

// ---- Subtitles -----------------------------------------------------------------------------------

/** The languages, the versions of the chosen one beside them, and how they look: beside these where there is room, else below. */
@Composable
private fun ColumnScope.SubtitleSheet(content: PlayerMenuContent, look: SubtitleLook, wide: Boolean, onSubtitle: (Int) -> Unit) {
    val shown = content.languages.firstOrNull { group -> group.versions.any { it.id == content.subtitle } }
    val (favorites, others) = content.languages.partition { it.own }
    val parted = favorites.isNotEmpty() && others.isNotEmpty()
    val lists: @Composable RowScope.() -> Unit = {
        val start = (favorites + others).indexOf(shown).let { if (it < 3) 0 else if (parted) it + 2 else it }
        LazyColumn(Modifier.weight(if (wide) 5f else 4f).fillMaxHeight().selectableGroup(), rememberLazyListState(start), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "off") { SheetRow("Off", on = shown == null, first = true, check = wide) { onSubtitle(-1) } }
            for (part in listOf(favorites, others)) {
                if (parted) (if (part === favorites) FAVORITES else OTHER_LANGUAGES).let { name -> item(key = "part $name") { PartName(name) } }
                items(part, key = { it.language }) { group ->
                    SheetRow(group.native, on = group === shown, first = parted && group === part.first(), check = wide) { if (group !== shown) onSubtitle(group.usual.id) }
                }
            }
        }
        Spacer(Modifier.width(if (wide) 16.dp else 8.dp))
        LazyColumn(Modifier.weight(if (wide) 7f else 5f).fillMaxHeight().selectableGroup(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (content.languages.isEmpty()) item(key = "none") { Text("No subtitles found", Modifier.padding(16.dp), color = Palette.TextDim, style = MaterialTheme.typography.bodyLarge) }
            items(shown?.versions.orEmpty(), key = { it.id }) { version ->
                // (Where there is little room the name has all of the line.)
                val below = if (wide) version.detail else listOfNotNull(version.detail, version.format).joinToString(", ")
                SheetRow(version.name, on = version.id == content.subtitle, first = version === shown?.versions?.first(), below, version.format.takeIf { wide }, inset = 16.dp) { onSubtitle(version.id) }
            }
        }
    }
    if (wide) Row(Modifier.weight(1f)) {
        lists()
        Column(Modifier.width(248.dp).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Delay(look)
            Size(look)
            Height(look)
            Background(look)
        }
    } else {
        Row(Modifier.weight(1f)) { lists() }
        Column(Modifier.fillMaxWidth().lineAbove().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Delay(look, Modifier.weight(1f))
                Size(look, Modifier.weight(1f))
            }
            if (look.height != null || look.background) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Height(look, Modifier.weight(1f))
                Background(look, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Delay(look: SubtitleLook, modifier: Modifier = Modifier) = Stepper("Delay", delayText(look.delayMs), modifier) { look.onDelay(look.delayMs + it * DELAY_STEP_MS) }

@Composable
private fun Size(look: SubtitleLook, modifier: Modifier = Modifier) {
    val sizes = SubtitleSize.entries
    val size = look.style.size
    Stepper("Size", "${(size.scale * 100).roundToInt()}%", modifier, less = size != sizes.first(), more = size != sizes.last()) {
        sizes.getOrNull(size.ordinal + it)?.let { next -> look.onStyle(look.style.copy(size = next)) }
    }
}

@Composable
private fun Height(look: SubtitleLook, modifier: Modifier = Modifier) {
    val height = look.height ?: return
    Stepper("Height", "$height%", modifier, less = height > 0, more = height < MOST_SUBTITLE_HEIGHT) { look.onHeight((height + it).coerceIn(0, MOST_SUBTITLE_HEIGHT)) }
}

@Composable
private fun Background(look: SubtitleLook, modifier: Modifier = Modifier) {
    if (look.background) Row(
        modifier.fillMaxWidth().clip(CircleShape).toggleable(look.style.background, role = Role.Switch) { look.onStyle(look.style.copy(background = it)) }.heightIn(min = 48.dp).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        // (Beside the others there is little room for large letters.)
        BasicText(
            "Background", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.copy(color = Palette.TextDim), maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.bodyMedium.fontSize, stepSize = 0.5.sp),
        )
        Switch(look.style.background, onCheckedChange = null)
    }
}

/** "0.0 s", "-1.5 s". */
fun delayText(ms: Int): String = "${if (ms < 0) "-" else ""}${abs(ms) / 1000}.${abs(ms) % 1000 / 100} s"

internal const val DELAY_STEP_MS = 100

/** Subtitles go up so far, in percent of the picture. */
const val MOST_SUBTITLE_HEIGHT = 40

@Composable
private fun Stepper(name: String, value: String, modifier: Modifier = Modifier, less: Boolean = true, more: Boolean = true, onStep: (Int) -> Unit) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RoundKey(Icons.Rounded.Remove, "$name: less", value, less) { onStep(-1) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(name, color = Palette.TextDim, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            Text(value, color = Palette.Text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
        }
        RoundKey(Icons.Rounded.Add, "$name: more", value, more) { onStep(1) }
    }
}

/** Held down it goes on by itself. */
@Composable
private fun RoundKey(icon: ImageVector, name: String, value: String, enabled: Boolean, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    Box(
        Modifier.size(48.dp).background(if (pressed && enabled) Palette.Outline else Palette.SlateHigh, CircleShape)
            .pointerInput(enabled) {
                if (enabled) detectTapGestures(onPress = {
                    pressed = true
                    var held = false
                    val going = scope.launch {
                        delay(400)
                        held = true
                        while (true) {
                            step()
                            delay(80)
                        }
                    }
                    val let = tryAwaitRelease()
                    going.cancel()
                    pressed = false
                    if (let && !held) step()
                })
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = name
                stateDescription = value
                if (enabled) onClick {
                    step()
                    true
                } else disabled()
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, Modifier.size(22.dp), tint = if (enabled) Palette.Text else Palette.Outline) }
}

// ---- Speed ---------------------------------------------------------------------------------------

@Composable
private fun Speeds(speeds: List<Float>, speed: Float, onSpeed: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (one in speeds) {
            val on = one == speed
            Box(
                Modifier.weight(1f).height(48.dp).clip(CircleShape).background(if (on) Palette.Amber else Palette.SlateHigh).selectable(on, role = Role.RadioButton) { onSpeed(one) }
                    .semantics { contentDescription = speedLabel(one) },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (one == 1f) "1x" else speedLabel(one), color = if (on) Palette.OnAmber else Palette.Text, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** "Normal", "1.25x", "0.5x", "2x". */
fun speedLabel(speed: Float): String =
    if (speed == 1f) "Normal" else (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString().trimEnd('0')) + "x"

/** A chosen chip, the same all over the app: amber words on a dark amber ground. */
@Composable
fun amberChip() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Palette.AmberDeep,
    selectedLabelColor = Palette.Amber,
    selectedTrailingIconColor = Palette.Amber,
)

/** The system back gesture closes a menu (Android). iOS has no system back: menus close by a tap. */
@Composable
expect fun MenuBackHandler(onBack: () -> Unit)
