package dev.streamdl.app.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.PanelRow
import dev.streamdl.app.ui.tv.SidePanel

/** One line of a row's menu. [danger]: it throws something away. */
class RowAction(val label: String, val danger: Boolean = false, val icon: ImageVector? = null, val run: () -> Unit)

/** The small menus of the app, all of one shape. On a television a list at the right, under [title]. */
@Composable
fun Menu(expanded: Boolean, onDismiss: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (!onTv) DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = MaterialTheme.shapes.medium, containerColor = Palette.SlateHigh, content = content)
    else if (expanded) SidePanel(title, onDismiss, content = content)
}

/** A small menu, opened by a long press on a row (and by [RowMenuButton]). No [actions]: there is none. */
class RowMenu internal constructor(open: MutableState<Boolean>, internal val actions: List<RowAction>, internal val title: String?, internal val facts: List<String>) {
    internal var open by open
    val hasActions: Boolean get() = actions.isNotEmpty()
    fun show() { open = true }
}

@Composable
fun rememberRowMenu(actions: List<RowAction>, title: String? = null, facts: List<String> = emptyList()): RowMenu {
    val open = remember { mutableStateOf(false) }
    // The actions are no state: a row that sets them and also asks for them would be composed again and again.
    return remember(actions, title) { RowMenu(open, actions, title, facts) }
}

/** `clickable`, and a long press opens [menu]. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.clickableWithMenu(menu: RowMenu, enabled: Boolean = true, onClickLabel: String? = null, role: Role? = null, onClick: () -> Unit): Modifier =
    combinedClickable(
        enabled = enabled, onClickLabel = onClickLabel, role = role,
        onLongClickLabel = menu.actions.singleOrNull()?.label ?: if (menu.actions.isEmpty()) null else "More",
        onLongClick = if (menu.actions.isEmpty()) null else ({ menu.open = true }),
        onClick = onClick,
    )

/** Put into the row: the menu opens at it. */
@Composable
fun RowMenuPopup(menu: RowMenu) {
    if (menu.actions.isEmpty()) return
    if (onTv) {
        if (menu.open) SidePanel(menu.title, { menu.open = false }, menu.facts) {
            menu.actions.forEach { action ->
                PanelRow(action.label, {
                    menu.open = false
                    action.run()
                }, icon = action.icon)
            }
        }
        return
    }
    Menu(expanded = menu.open, onDismiss = { menu.open = false }) {
        menu.actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(action.label, color = shade(if (action.danger) Palette.Rose else Palette.Text)) },
                onClick = {
                    menu.open = false
                    action.run()
                },
            )
        }
    }
}

/** The three dots at a row's end, with its menu. [name]: what a screen reader calls the row. */
@Composable
fun RowMenuButton(menu: RowMenu, name: String) {
    Box {
        IconButton(onClick = { menu.open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More for $name", tint = shade(Palette.TextDim)) }
        RowMenuPopup(menu)
    }
}
