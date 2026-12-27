package dev.streamdl.app.ui.discover

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.kindIcon
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.common.tileText
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideWidth
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.ExpandMore
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.abs
import kotlinx.coroutines.launch

// A page full of posters on a computer, and the small lists above it: for Discover, the library and the search.

/** Between two posters. */
internal val PosterGap = 14.dp
private val RowGap = 18.dp
private val Round = 6.dp

/** The least width of a poster, by the window's. */
internal fun posterLeast(window: Int): Int = (window * 8 / 100).coerceIn(120, 170)

/** A poster in a row, as wide as those of a grid over all of the page. */
@Composable
internal fun rowPosterWidth(): Dp = rowPoster(windowDp().width).dp

internal fun rowPoster(window: Int): Float {
    val gap = PosterGap.value
    val room = window - SideWidth.value - 2 * PageSide.value
    val count = ((room + gap) / (posterLeast(window) + gap)).toInt().coerceAtLeast(1)
    return (room - gap * (count - 1)) / count
}

/** The poster of a grid the keys are on. Read when it is drawn: nothing is composed again when it moves. */
@Stable
internal class GridPlace(index: Int = 0) {
    var index by mutableIntStateOf(index)
        private set

    /** The mouse chose it: not one of many that are passed. */
    var clicked = false
        private set

    fun go(to: Int, clicked: Boolean = false) {
        this.clicked = clicked
        index = to
    }

    companion object {
        val Saver: Saver<GridPlace, Int> = Saver(save = { it.index }, restore = { GridPlace(it) })
    }
}

/** From [at] in a grid of [count] in [columns]: null where the grid ends, the key goes on to what is beside it. */
internal fun step(at: Int, count: Int, columns: Int, to: FocusDirection): Int? {
    if (count == 0 || columns < 1) return null
    val last = count - 1
    return when (to) {
        FocusDirection.Left -> (at - 1).takeIf { at % columns > 0 }
        FocusDirection.Right -> (at + 1).takeIf { at % columns < columns - 1 && at < last }
        FocusDirection.Up -> (at - columns).takeIf { it >= 0 }
        // (The last row can be a short one. Below it is nothing.)
        FocusDirection.Down -> if (at + columns <= last) at + columns else if (at / columns < last / columns) last else at
        else -> null
    }
}

/**
 * [items] as posters. All of it is one stop for the Tab key; the arrow keys go from poster to poster ([place]) and
 * Enter opens one. [marked]: the ring stays on it, else it is there for the keys only. [below]: after the posters.
 */
@Composable
internal fun <T> PosterGrid(
    items: List<T>, id: (T) -> Any, name: (T) -> String, place: GridPlace, state: LazyGridState, marked: Boolean, onClick: (Int) -> Unit, onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier, below: LazyGridScope.() -> Unit = {}, poster: @Composable (item: T, ring: () -> Color?, onClick: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val least = posterLeast(windowDp().width)
    val input = LocalInputModeManager.current
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    // The keys work at once.
    LaunchedEffect(focus) { focus.requestFocus() }
    val all by rememberUpdatedState(items)
    val click by rememberUpdatedState(onClick)
    LazyVerticalGrid(
        columns = remember(least) { Alike(least.dp) },
        modifier = modifier.fillMaxSize().onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || !focused || event.isAltPressed || event.isCtrlPressed || event.isMetaPressed || event.isShiftPressed) return@onKeyEvent false
            val to = when (event.key) {
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.Enter, Key.NumPadEnter -> {
                    if (place.index !in items.indices) return@onKeyEvent false
                    onOpen(place.index)
                    return@onKeyEvent true
                }
                else -> return@onKeyEvent false
            }
            val next = step(place.index.coerceAtMost(items.lastIndex), items.size, state.layoutInfo.maxSpan, to) ?: return@onKeyEvent false
            // After a click the ring would not be seen.
            input.requestInputMode(InputMode.Keyboard)
            place.go(next)
            scope.launch { state.bringIn(next) }
            true
        }.focusRequester(focus).onFocusChanged { focused = it.isFocused }.focusTarget()
            .semantics { all.getOrNull(place.index)?.let { if (focused) contentDescription = name(it) } }
            .scrolls(state),
        state = state,
        contentPadding = PaddingValues(start = PageSide, end = PageSide, top = 5.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(PosterGap),
        verticalArrangement = Arrangement.spacedBy(RowGap),
    ) {
        itemsIndexed(items, key = { _, item -> id(item) }, contentType = { _, _ -> "poster" }) { index, item ->
            val at by rememberUpdatedState(index)
            val ring = remember(place, marked) {
                {
                    val keys = focused && input.inputMode == InputMode.Keyboard
                    if (place.index != at || !(marked || keys)) null else if (keys) Palette.Amber else Palette.Text
                }
            }
            val onPoster = remember(focus) {
                {
                    focus.requestFocus()
                    click(at)
                }
            }
            poster(item, ring, onPoster)
        }
        below()
    }
}

/** As many columns as there is room for, all of the very same width: the names under them stand on one line. */
private class Alike(private val least: Dp) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = ((availableSize + spacing) / (least.roundToPx() + spacing)).coerceAtLeast(1)
        return List(count) { (availableSize - spacing * (count - 1)) / count }
    }
}

/** Moves the page as little as needed for the poster at [index] to be seen whole. */
private suspend fun LazyGridState.bringIn(index: Int) {
    val info = layoutInfo
    val seen = info.visibleItemsInfo.firstOrNull() ?: return scrollToItem(index)
    // All rows are alike.
    val top = seen.offset.y + (index / info.maxSpan - seen.row) * (seen.size.height + info.mainAxisItemSpacing)
    val bottom = top + seen.size.height
    val room = info.viewportEndOffset - info.afterContentPadding
    val by = if (top < 0 || seen.size.height > room) top else if (bottom > room) bottom - room else return
    // It was left far behind with the wheel.
    if (abs(by) > 2 * info.viewportSize.height) scrollToItem(index) else animateScrollBy(by.toFloat(), tween(130, easing = LinearOutSlowInEasing))
}

/** Where the posters of a grid will be. */
internal fun LazyGridScope.blankPosters(light: State<Float>) = items(BLANKS, key = { "blank:$it" }, contentType = { "blank" }) { i ->
    BlankTile(Modifier.pulse(light).then(if (i == 0) Modifier.loading() else Modifier))
}

@Composable
internal fun BlankTile(modifier: Modifier = Modifier) = Column(modifier) {
    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Palette.Slate, RoundedCornerShape(Round)))
    BlankLine(DeskText.Under, 84.dp, Modifier.padding(top = 7.dp))
    BlankLine(DeskText.Small, 32.dp)
}

private const val BLANKS = 40

/**
 * A title's poster with its name, and [year] under that. The name is there once: a title without a picture has it in the
 * picture's place. [ring]: around the picture, asked for when it is drawn; under the mouse there always is one.
 */
@Composable
internal fun TitlePoster(
    picture: String?, name: String, kind: String, shape: PosterShape, ring: () -> Color?, onClick: () -> Unit, modifier: Modifier = Modifier, year: String? = null,
    progress: Float = 0f, asText: Boolean = picture.isNullOrBlank(),
    /** False: the grid it is in has the keys. */
    keys: Boolean = false,
    corner: @Composable BoxScope.() -> Unit = {},
) {
    val source = remember { MutableInteractionSource() }
    val over = source.collectIsHoveredAsState()
    var failed by remember(picture) { mutableStateOf(false) }
    val text = asText || failed
    Column(modifier.focusProperties { canFocus = keys }.clickable(source, null, onClick = onClick).handOverLink()) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(Kinds.shape(kind, shape).ratio()).drawWithContent {
                drawContent()
                (ring() ?: if (over.value) Palette.Text else null)?.let { outline(it) }
            },
        ) {
            Box(Modifier.matchParentSize().clip(RoundedCornerShape(Round))) {
                if (text) NameTile(name, kind, picture.takeIf { !failed })
                else TitlePicture(kind, picture, name, shape, Modifier.fillMaxSize(), showTitle = false, onFailed = { failed = true })
                if (progress > 0f) ThinProgress(progress, Modifier.align(Alignment.BottomCenter))
            }
            corner()
        }
        if (!text) Text(name, style = DeskText.Under, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
        if (year != null) Text(year, style = DeskText.Small, color = Palette.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (text) Modifier.padding(top = 7.dp) else Modifier)
    }
}

/** A little outside of what it is around. */
private fun DrawScope.outline(color: Color) {
    val line = 2.dp.toPx()
    val out = 3.dp.toPx()
    drawRoundRect(
        color, topLeft = Offset(-out, -out), size = Size(size.width + 2 * out, size.height + 2 * out),
        cornerRadius = CornerRadius(Round.toPx() + out), style = Stroke(line),
    )
}

/** [behind]: what its addon calls a poster, for a file. */
@Composable
private fun NameTile(name: String, kind: String, behind: String?) {
    Box(Modifier.fillMaxSize().background(Palette.SlateHigh)) {
        if (!behind.isNullOrBlank()) AsyncImage(imageModel(behind), contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.18f, modifier = Modifier.fillMaxSize())
        val icon = kindIcon(kind)
        val marked = icon != Icons.Rounded.Movie
        if (marked) Icon(icon, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.padding(10.dp).size(18.dp))
        Text(
            tileText(name), style = DeskText.Under, color = Palette.Text, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, top = if (marked) 34.dp else 10.dp, bottom = 10.dp).semantics { contentDescription = name },
        )
    }
}

/** A line of a [PickList]. [apart]: a rule is above it. */
internal class Pick(val text: String, val chosen: Boolean, val apart: Boolean = false, val onPick: () -> Unit)

/** What is chosen of a few or many things; a click shows all of them. [what]: what they are, for a screen reader. */
@Composable
internal fun PickList(what: String, text: String, modifier: Modifier = Modifier, picks: () -> List<Pick>) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.height(32.dp).press(role = Role.DropdownList) { open = true }.background(Palette.Slate).padding(start = 12.dp, end = 8.dp).semantics { contentDescription = "$what: $text" },
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics { })
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = Palette.Text, modifier = Modifier.size(18.dp))
        }
        if (open) Picks(remember { picks() }, onDismiss = { open = false })
    }
}

private val PickHeight = 33.dp
private val PicksMost = 420.dp

@Composable
private fun Picks(picks: List<Pick>, onDismiss: () -> Unit) {
    // It opens where the chosen one is.
    val chosen = picks.indexOfFirst { it.chosen }.coerceAtLeast(0)
    val scroll = rememberScrollState(with(LocalDensity.current) { (PickHeight * chosen - PicksMost / 2).roundToPx().coerceAtLeast(0) })
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    DropdownMenu(
        expanded = true, onDismissRequest = onDismiss, modifier = Modifier.heightIn(max = PicksMost).widthIn(min = 150.dp, max = 380.dp), offset = DpOffset(0.dp, 4.dp), scrollState = scroll,
        shape = RoundedCornerShape(9.dp), containerColor = Palette.Slate, border = BorderStroke(1.dp, Palette.Line), shadowElevation = 12.dp,
    ) {
        picks.forEachIndexed { index, pick ->
            if (pick.apart) Box(Modifier.padding(horizontal = 9.dp, vertical = 5.dp).fillMaxWidth().height(1.dp).background(Palette.Line))
            Row(
                Modifier.padding(horizontal = 5.dp).fillMaxWidth().heightIn(min = PickHeight).then(if (index == chosen) Modifier.focusRequester(focus) else Modifier).press(6.dp) {
                    onDismiss()
                    pick.onPick()
                }.semantics { selected = pick.chosen }.padding(start = 10.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(pick.text, style = DeskText.Body, color = Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 5.dp))
                Box(Modifier.size(16.dp)) { if (pick.chosen) Icon(Icons.Rounded.Check, contentDescription = null, tint = Palette.Amber) }
            }
        }
    }
}

/** The end of what stays above a list: a line, once something of the list is behind it. Only drawn. */
@Composable
internal fun ScrolledLine(state: ScrollableState) = Box(Modifier.fillMaxWidth().height(1.dp).drawBehind { if (state.canScrollBackward) drawRect(Palette.Line) })
