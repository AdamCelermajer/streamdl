package dev.streamdl.app.player

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette

/** The player's own menus, opened by the controller's subtitle (CC) and settings (gear) buttons. */
enum class PlayerMenu { SUBTITLES, SETTINGS }

/**
 * One line of a track menu. [id] is what the activity knows the choice by (-1: "Off" or
 * "Auto"); [detail] is a second, dimmer line.
 */
data class MenuChoice(val id: Int, val title: String, val detail: String?, val selected: Boolean)

/** What an open menu lists; filled by the activity when the menu is opened. */
data class PlayerMenuContent(
    val subtitles: List<MenuChoice> = emptyList(),
    val audio: List<MenuChoice> = emptyList(),
    val speeds: List<Float> = emptyList(),
    val speed: Float = 1f,
)

/**
 * The open menu: an opaque panel at the right edge, the full height of the screen, over a
 * scrim that closes it. Drawn over the video and its controls, so nothing of the controller
 * shows through or overlaps a line; the list scrolls, so its last line is never cut off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BoxScope.PlayerMenuPanel(
    menu: PlayerMenu,
    content: PlayerMenuContent,
    onSubtitle: (Int) -> Unit,
    onAudio: (Int) -> Unit,
    onSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
    /**
     * How subtitles look, shown under the tracks of the subtitle menu (one place for everything
     * about subtitles). Null: not offered. [styleBackground]: the background switch is offered
     * (the player can draw a box behind the text).
     */
    subtitleStyle: SubtitleStyle? = null,
    onSubtitleStyle: (SubtitleStyle) -> Unit = {},
    styleBackground: Boolean = true,
    /** The settings menu's last line, "Open in another app". Null: not offered. */
    otherPlayer: String? = null,
    onOtherPlayer: () -> Unit = {},
) {
    MenuBackHandler(onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close the menu", onClick = onDismiss),
    )
    Surface(
        color = Palette.Night,
        contentColor = Palette.Text,
        shape = if (onTv) RectangleShape else MaterialTheme.shapes.large,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(if (onTv) 0.dp else 12.dp)
            .width(if (onTv) 440.dp else 340.dp)
            .fillMaxHeight(),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = if (onTv) 28.dp else 20.dp, end = 4.dp, top = if (onTv) 28.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (menu == PlayerMenu.SUBTITLES) "Subtitles" else "Playback settings",
                    style = if (onTv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (!onTv) IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close the menu") }
            }
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 12.dp)) {
                when (menu) {
                    PlayerMenu.SUBTITLES -> {
                        choices(content.subtitles, onSubtitle)
                        if (subtitleStyle != null) subtitleStyleItems(subtitleStyle, onSubtitleStyle, styleBackground)
                    }
                    PlayerMenu.SETTINGS -> {
                        if (content.speeds.isNotEmpty()) {
                            item(key = "speed-h") { SectionTitle("Speed") }
                            item(key = "speed") {
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (speed in content.speeds) {
                                        FilterChip(
                                            selected = speed == content.speed,
                                            onClick = { onSpeed(speed) },
                                            label = { Text(speedLabel(speed)) },
                                            colors = amberChip(),
                                        )
                                    }
                                }
                            }
                        }
                        if (content.audio.isNotEmpty()) {
                            item(key = "audio-h") { SectionTitle("Audio") }
                            choices(content.audio, onAudio)
                        }
                        if (otherPlayer != null) item(key = "other") {
                            TextButton(onClick = onOtherPlayer, modifier = Modifier.padding(start = 8.dp, top = 12.dp)) { Text(otherPlayer) }
                        }
                    }
                }
            }
        }
    }
}

/** The subtitle menu's "Style" part: text size and background. Applied at once, kept for the next video. */
@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.subtitleStyleItems(style: SubtitleStyle, onChange: (SubtitleStyle) -> Unit, withBackground: Boolean) {
    item(key = "style-h") { SectionTitle("Style") }
    item(key = "style-size") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("Text size", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (size in SubtitleSize.entries) {
                    FilterChip(
                        selected = style.size == size,
                        onClick = { onChange(style.copy(size = size)) },
                        label = { Text(size.label) },
                        colors = amberChip(),
                        modifier = Modifier.semantics { contentDescription = "Subtitle size ${size.spoken}" },
                    )
                }
            }
        }
    }
    if (withBackground) {
        item(key = "style-bg") {
            // The whole line is the switch, named for a screen reader by its text.
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = style.background, role = Role.Switch, onValueChange = { onChange(style.copy(background = it)) })
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Background", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 16.dp))
                Switch(checked = style.background, onCheckedChange = null)
            }
        }
    }
}

private fun LazyListScope.choices(list: List<MenuChoice>, onChoose: (Int) -> Unit) {
    items(list, key = { "c:${it.id}" }) { choice -> ChoiceRow(choice, onClick = { onChoose(choice.id) }) }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        if (onTv) text else text.uppercase(),
        style = if (onTv) MaterialTheme.typography.titleMedium else Overline,
        color = if (onTv) Palette.Text else Palette.Amber,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp),
    )
}

@Composable
private fun ChoiceRow(choice: MenuChoice, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        Modifier
            .padding(horizontal = if (onTv) 12.dp else 0.dp)
            .fillMaxWidth()
            .then(if (onTv) Modifier.lit(on) else Modifier)
            .selectable(selected = choice.selected, interactionSource = touches, indication = if (onTv) null else LocalIndication.current, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = if (onTv) 16.dp else 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { Lit(on) {
        Column(Modifier.weight(1f)) {
            Text(
                choice.title,
                style = MaterialTheme.typography.bodyLarge,
                color = shade(if (choice.selected) Palette.Amber else Palette.Text),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            choice.detail?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = shade(Palette.TextDim), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (choice.selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = shade(Palette.Amber))
        }
    } }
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
