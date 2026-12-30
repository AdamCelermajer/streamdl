package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.posterFor
import kotlinx.coroutines.delay

/** Solid where the list stands, and gone before the middle of the screen: how much of the room is where, from left to right. */
internal val BesideStops = listOf(0f to 0f, 0.333f to 0f, 0.42f to 0.3f, 0.51f to 0.78f, 0.592f to 0.985f, 1f to 1f)

/** All of the page is as much darker while the list is there. */
internal const val DIMMED = 0.45f

/** Both at once. (One over the other is the same, and the whole screen painted twice.) */
internal fun besideAndDimmed(): List<Pair<Float, Color>> = BesideStops.map { (at, room) -> at to Stage.Room.copy(alpha = 1 - (1 - DIMMED) * (1 - room)) }

private val Beside = Brush.horizontalGradient(*besideAndDimmed().toTypedArray())

/** Over a film, which goes on beside it. */
private val BesideFilm = Brush.horizontalGradient(0f to Color(0x00060504), 0.458f to Color(0x00060504), 0.54f to Color(0x7D060504), 0.625f to Color(0xF7060504), 1f to Color(0xF7060504))

/** Longer than a list needs to take the remote to the line it begins at. */
private const val FOCUS_AGAIN_MS = 250L

/** A new window has no focus of its own, and what had it in here can go: OK would do nothing. */
@Composable
internal fun Modifier.keepsRemote(): Modifier {
    val panel = remember { FocusRequester() }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(held) {
        while (!held) {
            delay(FOCUS_AGAIN_MS)
            runCatching { panel.requestFocus() }
        }
    }
    return onFocusChanged { held = it.hasFocus }.focusRequester(panel).focusGroup()
}

/** Every choice opens here: a list at the right, over the page it belongs to. [facts]: under the title. [film]: a film runs behind it. */
@Composable
fun SidePanel(title: String?, onDismiss: () -> Unit, facts: List<String> = emptyList(), film: Boolean = false, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        DisposableEffect(Unit) {
            Scene.over++
            onDispose { Scene.over-- }
        }
        Platform.current.Undimmed()
        val here = remember { Animatable(0f) }
        LaunchedEffect(Unit) { here.animateTo(1f, tween(220, easing = Settles)) }
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = here.value }.drawBehind { drawRect(if (film) BesideFilm else Beside) },
        ) {
            CompositionLocalProvider(LocalContentColor provides Stage.Paper) {
                Column(Modifier.padding(start = 596.dp, top = 44.dp).width(308.dp).fillMaxHeight().graphicsLayer { translationX = (1 - here.value) * 24.dp.toPx() }.keepsRemote()) {
                    if (title != null) Text(title, Modifier.padding(horizontal = 16.dp).padding(bottom = if (facts.isEmpty()) 12.dp else 6.dp), style = posterFor(title, MaterialTheme.typography.headlineMedium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (facts.isNotEmpty()) Facts(facts, null, Modifier.padding(horizontal = 16.dp).padding(bottom = 22.dp))
                    if (scrolls) Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
                    else content()
                }
            }
        }
    }
}

/** A line of a [SidePanel]. [chosen]: it is so now, and the remote begins there. [sign]: at the end, for a line that leads on. */
@Composable
fun PanelRow(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, value: String? = null, chosen: Boolean = false, sign: ImageVector? = null, begins: Boolean = chosen) =
    PanelLine(onClick, modifier, begins) { on ->
        if (icon != null) Icon(icon, null, Modifier.size(22.dp))
        Text(
            text, Modifier.weight(1f), style = if (on || chosen) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = shade(if (chosen) Stage.Paper else RowWords), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (value != null) Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1)
        if (chosen) Icon(House.check, "Chosen", Modifier.size(20.dp), tint = shade(Stage.Lamp))
        else if (sign != null) Icon(sign, null, Modifier.size(20.dp), tint = shade(Stage.Mid))
    }

private val RowWords = Color(0xFFE9E1D6)

/** The line itself; [content] stands in the colours of its light. */
@Composable
internal fun PanelLine(onClick: () -> Unit, modifier: Modifier = Modifier, begins: Boolean = false, height: Dp = 42.dp, content: @Composable RowScope.(on: Boolean) -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    val here = remember { FocusRequester() }
    if (begins) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { here.requestFocus() }
    }
    Row(
        modifier.focusRequester(here).fillMaxWidth().height(height).lit(on).clickable(touches, null, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) { Lit(on) { content(on) } }
}

/** A key beside a [TvPick]: it leads to another page. */
@Composable
internal fun TvWord(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(modifier.height(36.dp).lit(on, Stage.Rest, 18.dp).clickable(touches, null, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Lit(on) { Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    }
}

/** A choice of one: a key that says what is chosen, and opens the others under [title]. */
@Composable
fun <T> TvPick(title: String, chosen: String, options: List<T>, label: (T) -> String, isChosen: (T) -> Boolean, onChoose: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.height(36.dp).lit(on, Stage.Rest, 18.dp).clickable(touches, null, role = Role.Button, onClickLabel = title) { open = true }.padding(start = 16.dp, end = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Text(chosen, Modifier.widthIn(max = 200.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(House.down, null, Modifier.size(18.dp))
        }
    }
    if (open) SidePanel(title, { open = false }, scrolls = false) {
        val at = remember { options.indexOfFirst(isChosen) }
        // (A source of channels can have some hundred groups.)
        LazyColumn(Modifier.weight(1f), rememberLazyListState((at - 4).coerceAtLeast(0)), contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(options) { option ->
                PanelRow(label(option), {
                    open = false
                    onChoose(option)
                }, chosen = isChosen(option))
            }
        }
    }
}
