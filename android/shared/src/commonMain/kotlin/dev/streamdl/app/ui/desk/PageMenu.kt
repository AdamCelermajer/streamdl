package dev.streamdl.app.ui.desk

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette

// Menus on a computer: low lines, and one menu for a whole page that opens where it is asked for.

/** A line of a menu. [danger]: it throws something away. [apart]: a rule is above it. */
internal class MenuLine(val text: String, val icon: ImageVector? = null, val chosen: Boolean = false, val danger: Boolean = false, val apart: Boolean = false, val run: () -> Unit)

private val LineHeight = 42.dp
private val MostHeight = 520.dp

/** Opens under what it stands in, at the line that is chosen. The arrow keys go through it. [title]: above the lines. [start]: how far from the start of that. */
@Composable
internal fun DeskMenu(expanded: Boolean, onDismiss: () -> Unit, title: String? = null, start: Dp = 0.dp, lines: () -> List<MenuLine>) {
    if (!expanded) return
    val all = remember { lines() }
    val first = all.indexOfFirst { it.chosen }.coerceAtLeast(0)
    val scroll = rememberScrollState(with(LocalDensity.current) { (LineHeight * first - MostHeight / 2).roundToPx().coerceAtLeast(0) })
    val focus = remember { FocusRequester() }
    // (After a click of the mouse nothing takes the focus.)
    LaunchedEffect(focus) { if (all.isNotEmpty()) focus.requestFocus() }
    MenuGround(onDismiss, scroll = scroll, start = start) {
        // A list of icons, or of what can be chosen: the text starts at the same place in all lines.
        val icons = all.any { it.icon != null }
        val choice = all.any { it.chosen }
        if (title != null) Text(title, style = DeskText.Small, color = Palette.TextDim, maxLines = 1, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 6.dp))
        all.forEachIndexed { index, line ->
            if (line.apart) MenuRule()
            Row(
                Modifier.fillMaxWidth().heightIn(min = LineHeight).then(if (index == first) Modifier.focusRequester(focus) else Modifier).press(7.dp) {
                    onDismiss()
                    line.run()
                }.then(if (choice) Modifier.semantics { selected = line.chosen } else Modifier).padding(start = 14.dp, end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icons) Box(Modifier.size(22.dp)) { line.icon?.let { Icon(it, contentDescription = null, tint = if (line.danger) Palette.Rose else Palette.TextDim) } }
                Text(line.text, style = DeskText.Body, color = if (line.danger) Palette.Rose else Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 5.dp))
                if (choice) Box(Modifier.size(20.dp)) { if (line.chosen) Icon(Ph.Check, contentDescription = null, tint = Palette.Amber) }
            }
        }
    }
}

/** What a menu's lines are on. */
@Composable
internal fun MenuGround(onDismiss: () -> Unit, modifier: Modifier = Modifier.widthIn(min = 200.dp, max = 460.dp), scroll: ScrollState = rememberScrollState(), start: Dp = 0.dp, lines: @Composable ColumnScope.() -> Unit) = DropdownMenu(
    expanded = true, onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = MostHeight).then(modifier).padding(horizontal = 5.dp), offset = DpOffset(start, 4.dp), scrollState = scroll,
    shape = RoundedCornerShape(12.dp), containerColor = Palette.Slate, border = BorderStroke(1.dp, Color(0x14F3F2EF)), shadowElevation = 12.dp, content = lines,
)

/** Between two groups of lines. */
@Composable
internal fun MenuRule() = Box(Modifier.padding(horizontal = 4.dp, vertical = 5.dp).fillMaxWidth().height(1.dp).background(Palette.Line))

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
    // (A line of it can open another one in its place.)
    key(menu.lines) { Box(Modifier.atMouse(at)) { DeskMenu(expanded = true, onDismiss = menu::close, lines = menu.lines) } }
}

/** [press], with a menu for the mouse's right button and the menu key. */
@Composable
internal fun Modifier.pressWithMenu(
    menu: () -> List<MenuLine>, round: Dp = 7.dp, enabled: Boolean = true, label: String? = null, role: Role? = Role.Button, source: MutableInteractionSource? = null, onClick: () -> Unit,
): Modifier {
    val page = LocalPageMenu.current
    return menuKey { page.show(it, menu) }.press(round, enabled, label, role, source, onClick).rightClick { page.show(it, menu) }
}

/** What is chosen, and all there is to choose from in a menu under it. [name]: what these are, for a screen reader. */
@Composable
internal fun Select(text: String, modifier: Modifier = Modifier, name: String? = null, quiet: Boolean = false, style: TextStyle = DeskText.Strong, gap: Dp = 6.dp, lines: () -> List<MenuLine>) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        SelectButton(text, name = name, quiet = quiet, style = style, gap = gap) { open = true }
        // Its words are right under what is chosen.
        DeskMenu(open, onDismiss = { open = false }, start = (-7).dp, lines = lines)
    }
}

/** What is chosen, and the arrow that says there is more. */
@Composable
internal fun SelectButton(text: String, modifier: Modifier = Modifier, name: String? = null, quiet: Boolean = false, style: TextStyle = DeskText.Strong, gap: Dp = 6.dp, onClick: () -> Unit) = Row(
    modifier.height(42.dp).press(8.dp, role = Role.DropdownList, onClick = onClick).padding(horizontal = 12.dp)
        .then(if (name == null) Modifier else Modifier.semantics { contentDescription = "$name: $text" }),
    horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, style = style, color = if (quiet) Palette.TextDim else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).wrapContentHeight(unbounded = true).then(if (name == null) Modifier else Modifier.clearAndSetSemantics { }))
    Icon(Ph.Down, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(16.dp))
}
