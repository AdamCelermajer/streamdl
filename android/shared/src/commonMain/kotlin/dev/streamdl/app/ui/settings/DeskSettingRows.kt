package dev.streamdl.app.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.theme.Palette

// What the pages of the settings, the addons and the downloads are made of on a computer.

/** How wide a page of lines is at most, and what is beside its groups. */
internal val LinesPage = 1120.dp + PageSide * 2
private val Hair = Palette.Text.copy(alpha = 0.1f)
private val Name = DeskText.Body.copy(fontSize = 18.sp)
private val Value = Name.copy(fontWeight = FontWeight.Medium)

/** The page's name, something small [beside] it, and what can be done on it at the right ([actions]). */
@Composable
internal fun PageHead(title: String, modifier: Modifier = Modifier, beside: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) = Row(
    modifier.fillMaxWidth().padding(start = PageSide, end = PageSide, top = 18.dp).height(54.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, style = DeskText.Page, color = Palette.Text, maxLines = 1, modifier = Modifier.padding(bottom = if (beside == null) 0.dp else 10.dp).semantics { heading() })
    // (On one line with the name's letters.)
    Box(Modifier.weight(1f).padding(start = 16.dp, top = 7.dp)) { beside?.invoke() }
    actions()
}

/** Something to do that is only a word. Where [text] starts and ends is where it is put: its ground, seen under the mouse, is around that. */
@Composable
internal fun WordOnly(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Text, onClick: () -> Unit) = Text(
    text, style = Name.copy(fontWeight = FontWeight.Bold), color = if (enabled) color else color.copy(alpha = 0.5f), maxLines = 1,
    modifier = modifier.reaches(12.dp).press(8.dp, enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
)

/** As much wider at both sides than the place it takes. */
private fun Modifier.reaches(over: Dp): Modifier = layout { measurable, constraints ->
    val more = over.roundToPx()
    val placed = measurable.measure(constraints.offset(horizontal = 2 * more))
    layout((placed.width - 2 * more).coerceAtLeast(0), placed.height) { placed.place(-more, 0) }
}

/** One of a few things of which one is shown: a group of settings, a kind of addon. */
@Composable
internal fun Pick(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.height(42.dp).reaches(12.dp).press(8.dp, role = Role.Tab, onClick = onClick).semantics { selected = on }.padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart,
) { Text(text, style = if (on) Name.copy(fontWeight = FontWeight(650)) else Name, color = if (on) Palette.Text else Palette.TextDim, maxLines = 1) }

/** Around some [SettingLine]s: there is a hair between them, and none below the last. */
@Composable
internal fun SettingLines(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().drawWithContent { clipRect(-size.width, 0f, 2 * size.width, size.height - 1.dp.toPx()) { this@drawWithContent.drawContent() } }, content = content)

internal fun Modifier.hairBelow(start: Dp = 0.dp, end: Dp = 0.dp): Modifier =
    drawBehind { drawRect(Hair, topLeft = Offset(start.toPx(), size.height - 1.dp.toPx()), size = Size(size.width - (start + end).toPx(), 1.dp.toPx())) }

@Composable
internal fun SettingLine(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().hairBelow().heightIn(min = 60.dp).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically, content = content,
)

/** A name, and at the right its [value]. */
@Composable
internal fun Setting(name: String, color: Color = Palette.Text, value: @Composable RowScope.() -> Unit = {}) = SettingLine {
    Text(name, style = Name, color = color, modifier = Modifier.weight(1f))
    value()
}

/** What is said at the right of a line, and cannot be changed there. */
@Composable
internal fun Said(text: String, modifier: Modifier = Modifier, color: Color = Palette.TextDim) = Text(text, style = Value, color = color, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = modifier)

/** One of a few fixed values, chosen in a menu. */
@Composable
internal fun <T> Choice(name: String, choices: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) = Setting(name) {
    Select(label(chosen), Modifier.reaches(12.dp), name = name, style = Value) { choices.map { choice -> MenuLine(label(choice), chosen = choice == chosen) { onChoose(choice) } } }
}

/** On or off. */
@Composable
internal fun Switched(name: String, on: Boolean, onChange: (Boolean) -> Unit) = Setting(name) {
    val at by animateFloatAsState(if (on) 1f else 0f, tween(120))
    Box(
        Modifier.size(44.dp, 26.dp).clip(CircleShape).toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = name }.drawBehind {
            drawRect(lerp(Palette.Text.copy(alpha = 0.19f), Palette.Text, at))
            drawCircle(lerp(Palette.Text, Palette.Ink, at), 10.dp.toPx(), Offset((13 + 18 * at).dp.toPx(), size.height / 2))
        },
    )
}
