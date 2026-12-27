package dev.streamdl.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.icons.ExpandMore
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette

// What the pages of the settings and of the addons are made of on a computer.

/** The page's name, with what can be done on it at the right ([actions]). */
@Composable
internal fun PageHead(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(start = PageSide, end = PageSide, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = DeskText.Page, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

/** One of a few things of which one is shown: a group of settings, a kind of addon. */
@Composable
internal fun Pick(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 36.dp).press(9.dp, role = Role.Tab, onClick = onClick).background(if (on) Palette.SlateHigh else Color.Transparent)
            .semantics { selected = on }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = if (on) DeskText.Strong else DeskText.Body, color = if (on) Palette.Text else Palette.TextDim, maxLines = 1) }
}

/** A line with a hair below it. */
@Composable
internal fun SettingLine(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.fillMaxWidth().heightIn(min = 52.dp)
        .drawBehind { drawRect(Palette.Line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx())) }
        .padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content,
)

/** A name, and at the right its [value]. */
@Composable
internal fun Setting(name: String, value: @Composable RowScope.() -> Unit = {}) = SettingLine {
    Text(name, style = DeskText.Body, color = Palette.Text, modifier = Modifier.weight(1f))
    value()
}

/** One of a few fixed values, chosen in a menu. */
@Composable
internal fun <T> Choice(name: String, choices: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) = Setting(name) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.heightIn(min = 32.dp).press(role = Role.DropdownList) { open = true }.background(Palette.Slate).semantics { contentDescription = name }.padding(start = 12.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(chosen), style = DeskText.Body, color = Palette.Text, maxLines = 1)
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(18.dp))
        }
        ChoiceMenu(open, choices.map { choice -> MenuItem(label(choice), chosen = choice == chosen) { onChoose(choice) } }) { open = false }
    }
}

/** A button that opens a menu. */
@Composable
internal fun MenuButton(text: String, items: List<MenuItem>) {
    var open by remember { mutableStateOf(false) }
    Box {
        DeskButton(text, Modifier.heightIn(max = 32.dp)) { open = true }
        ChoiceMenu(open, items) { open = false }
    }
}

/** The keys start at what is chosen now: in a long menu it is in sight. */
@Composable
private fun ChoiceMenu(open: Boolean, items: List<MenuItem>, onClose: () -> Unit) = Menu(expanded = open, onDismiss = onClose) {
    val first = remember { FocusRequester() }
    if (items.any { it.chosen }) LaunchedEffect(open) {
        withFrameNanos { }
        if (open) runCatching { first.requestFocus() }
    }
    items.forEach { item ->
        DropdownMenuItem(
            text = { Text(item.label, style = DeskText.Body, color = if (item.chosen) Palette.Amber else Palette.Text) },
            onClick = {
                onClose()
                item.run()
            },
            modifier = Modifier.heightIn(max = 38.dp).then(if (item.chosen) Modifier.focusRequester(first) else Modifier),
        )
    }
}
