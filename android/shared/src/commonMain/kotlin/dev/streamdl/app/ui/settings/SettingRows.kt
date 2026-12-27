package dev.streamdl.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.DropdownMenuItem
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.KeyboardArrowRight
import dev.streamdl.app.ui.theme.Overline
import dev.streamdl.app.ui.theme.Palette

// Settings are rows: a name, and what is chosen. The choices are in a menu, not on the page.

/** Rows that belong together. */
@Composable
internal fun Card(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(Palette.Night).padding(vertical = 6.dp)) {
        if (title != null) {
            Text(title.uppercase(), style = Overline, color = Palette.Amber, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp))
        }
        content()
    }
}

@Composable
private fun SettingRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

@Composable
private fun Value(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = shade(Palette.TextDim), textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Opens another page. [start]: before the name. */
@Composable
internal fun PageRow(name: String, value: String? = null, start: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    SettingRow(Modifier.clickable(interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), role = Role.Button, onClick = onClick)) {
        start?.invoke()
        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (value != null) Value(value)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = shade(Palette.TextFaint))
    }
}

/** What can be picked in the menu of a [MenuRow]. */
internal class MenuItem(val label: String, val chosen: Boolean = false, val run: () -> Unit)

/** A tap opens a menu at the value. */
@Composable
internal fun MenuRow(name: String, value: String, items: List<MenuItem>) {
    var open by remember { mutableStateOf(false) }
    SettingRow(Modifier.clickable(interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), role = Role.DropdownList) { open = true }) {
        Text(name, style = MaterialTheme.typography.titleSmall)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            // The menu opens at the value, not at the empty space before it.
            Box {
                Value(value)
                Menu(expanded = open, onDismiss = { open = false }) {
                    items.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(item.label, color = shade(if (item.chosen) Palette.Amber else Palette.Text)) },
                            onClick = {
                                open = false
                                item.run()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** One of a few fixed values. */
@Composable
internal fun <T> ChoiceRow(name: String, choices: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) =
    MenuRow(name, label(chosen), choices.map { choice -> MenuItem(label(choice), chosen = choice == chosen) { onChoose(choice) } })

/** On or off: the whole row is the switch. */
@Composable
internal fun SwitchRow(name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    SettingRow(Modifier.toggleable(on, interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), role = Role.Switch, onValueChange = onChange)) {
        Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}
