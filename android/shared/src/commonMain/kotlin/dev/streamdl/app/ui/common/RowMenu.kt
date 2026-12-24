package dev.streamdl.app.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import dev.streamdl.app.ui.theme.Palette

/** A small menu with one line, opened by a long press on a row. [label] null: there is none. */
class RowMenu(val label: String?) {
    internal var open by mutableStateOf(false)
}

@Composable
fun rememberRowMenu(label: String?): RowMenu = remember(label) { RowMenu(label) }

/** `clickable`, and a long press opens [menu]. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.clickableWithMenu(menu: RowMenu, enabled: Boolean = true, onClickLabel: String? = null, role: Role? = null, onClick: () -> Unit): Modifier =
    combinedClickable(
        enabled = enabled, onClickLabel = onClickLabel, role = role,
        onLongClickLabel = menu.label, onLongClick = if (menu.label == null) null else ({ menu.open = true }),
        onClick = onClick,
    )

/** Put into the row: the menu opens at it. */
@Composable
fun RowMenuPopup(menu: RowMenu, onSelect: () -> Unit) {
    val label = menu.label ?: return
    DropdownMenu(expanded = menu.open, onDismissRequest = { menu.open = false }, containerColor = Palette.SlateHigh) {
        DropdownMenuItem(
            text = { Text(label) },
            onClick = {
                menu.open = false
                onSelect()
            },
        )
    }
}
