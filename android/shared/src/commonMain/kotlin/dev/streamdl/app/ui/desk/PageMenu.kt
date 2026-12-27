package dev.streamdl.app.ui.desk

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.ExpandMore
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette

// Menus on a computer: low lines, and one menu for a whole page that opens where it is asked for.

/** A line of a menu. [danger]: it throws something away. */
internal class MenuLine(val text: String, val icon: ImageVector? = null, val chosen: Boolean = false, val danger: Boolean = false, val run: () -> Unit)

/** Opens under what it stands in. The arrow keys go through it. */
@Composable
internal fun DeskMenu(expanded: Boolean, onDismiss: () -> Unit, lines: () -> List<MenuLine>) {
    if (!expanded) return
    DropdownMenu(
        expanded = true, onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = 340.dp).widthIn(min = 160.dp).padding(horizontal = 5.dp), offset = DpOffset(0.dp, 4.dp),
        shape = RoundedCornerShape(9.dp), containerColor = Palette.Slate, border = BorderStroke(1.dp, Color(0x24F5F1EB)), shadowElevation = 12.dp,
    ) {
        val all = remember { lines() }
        // A list of icons, or of what can be chosen: the text starts at the same place in all lines.
        val icons = all.any { it.icon != null }
        val choice = all.any { it.chosen }
        all.forEach { line ->
            Row(
                Modifier.fillMaxWidth().height(33.dp).press(6.dp) {
                    onDismiss()
                    line.run()
                }.padding(start = 10.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icons) Box(Modifier.size(17.dp)) { line.icon?.let { Icon(it, contentDescription = null, tint = if (line.danger) Palette.Rose else Palette.TextDim) } }
                Text(line.text, style = DeskText.Body, color = if (line.danger) Palette.Rose else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (choice) Box(Modifier.size(16.dp)) { if (line.chosen) Icon(Icons.Rounded.Check, contentDescription = "Chosen", tint = Palette.Amber) }
            }
        }
    }
}

/** The menu of what is on the page: made only when it is asked for, whatever the number of rows. */
@Stable
internal class PageMenu {
    internal var at by mutableStateOf<Offset?>(null)
        private set
    internal var lines: () -> List<MenuLine> = { emptyList() }
        private set

    /** [at]: in the window. */
    fun show(at: Offset, lines: () -> List<MenuLine>) {
        if (lines().isEmpty()) return
        this.lines = lines
        this.at = at
    }

    internal fun close() {
        at = null
    }
}

internal val LocalPageMenu = staticCompositionLocalOf { PageMenu() }

@Composable
internal fun PageMenuPopup(menu: PageMenu) {
    val at = menu.at ?: return
    Box(Modifier.atMouse(at)) { DeskMenu(expanded = true, onDismiss = menu::close, lines = menu.lines) }
}

/** [press], with a menu for the mouse's right button and the menu key. */
@Composable
internal fun Modifier.pressWithMenu(
    menu: () -> List<MenuLine>, round: Dp = 7.dp, enabled: Boolean = true, label: String? = null, role: Role? = Role.Button, source: MutableInteractionSource? = null, onClick: () -> Unit,
): Modifier {
    val page = LocalPageMenu.current
    return menuKey { page.show(it, menu) }.press(round, enabled, label, role, source, onClick).rightClick { page.show(it, menu) }
}

/** What is chosen, and all there is to choose from in a menu under it. */
@Composable
internal fun Select(text: String, modifier: Modifier = Modifier, name: String? = null, quiet: Boolean = false, lines: () -> List<MenuLine>) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.height(32.dp).press(role = Role.DropdownList, label = name) { open = true }.background(if (quiet) Color.Transparent else Palette.Slate).padding(start = 12.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = DeskText.Body, color = if (quiet) Palette.TextDim else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = if (quiet) Palette.TextDim else Palette.Text, modifier = Modifier.size(18.dp))
        }
        DeskMenu(open, onDismiss = { open = false }, lines)
    }
}
