package dev.streamdl.app.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.MoreVert
import dev.streamdl.app.ui.theme.Palette

/** One line of a row's menu. */
class RowAction(val label: String, val run: () -> Unit)

/** A small menu, opened by a long press on a row (and by [RowMenuButton]). No [actions]: there is none. */
class RowMenu {
    internal var open by mutableStateOf(false)
    internal var actions by mutableStateOf<List<RowAction>>(emptyList())
    val hasActions: Boolean get() = actions.isNotEmpty()
}

@Composable
fun rememberRowMenu(actions: List<RowAction>): RowMenu {
    val menu = remember { RowMenu() }
    menu.actions = actions
    return menu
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
    DropdownMenu(expanded = menu.open, onDismissRequest = { menu.open = false }, containerColor = Palette.SlateHigh) {
        menu.actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(action.label) },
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
        IconButton(onClick = { menu.open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More for $name", tint = Palette.TextDim) }
        RowMenuPopup(menu)
    }
}
