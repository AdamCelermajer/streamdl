package dev.streamdl.app.ui.discover

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.asksAhead
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.common.tileText
import dev.streamdl.app.ui.desk.ArtAhead
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Hint
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.TimeLine
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlin.math.abs
import kotlinx.coroutines.launch

// A page full of posters on a computer, and what is above it: for Discover and the library; the rows are in DeskRows.kt.

private val GridGap = 20.dp
private val LineGap = 26.dp

/** Between a poster and what is outside of the line around it. */
internal val RingRoom = 8.dp

/** The corners of a picture. */
internal val PictureShape = RoundedCornerShape(6.dp)

/** Narrower than this no poster of a grid is. */
private const val LEAST = 140

/** How many posters of [usual] width or a little more fill [room] (all in dp); at least [few], where they are not too small then. */
internal fun postersIn(room: Float, usual: Float, few: Int, gap: Float = GridGap.value): Int {
    fun fit(width: Float) = ((room + gap) / (width + gap)).toInt()
    return maxOf(fit(usual), minOf(few, fit(LEAST.toFloat())), 1)
}

/** What a page is called, in the poster letters, and beside that what is chosen from. [title] null: the name is such a choice itself. [atEnd]: at the right. */
@Composable
internal fun DeskHead(title: String?, modifier: Modifier = Modifier, end: Dp = PageSide, atEnd: @Composable () -> Unit = {}, beside: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = PageSide, end = end, top = 18.dp, bottom = LineGap - RingRoom).height(54.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy((-2).dp), verticalAlignment = Alignment.CenterVertically) {
            if (title != null) Text(title, style = DeskText.Page, color = Palette.Text, maxLines = 1, modifier = Modifier.padding(end = 37.dp).semantics { heading() })
            beside()
        }
        atEnd()
    }
}

/** One of the choices in a [DeskHead]. */
@Composable
internal fun RowScope.HeadSelect(text: String, name: String, lines: () -> List<MenuLine>) =
    Select(text, Modifier.weight(1f, fill = false), name = name, style = DeskText.Body.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium), gap = 10.dp, lines = lines)

/** The poster of a grid the keys are on. Read when it is drawn: nothing is composed again when it moves. */
@Stable
internal class GridPlace(index: Int = 0) {
    var index by mutableIntStateOf(index)
        private set

    /** The keys went there: it may be one of many that are passed. */
    var passing = false
        private set

    fun go(to: Int, passing: Boolean = false) {
        this.passing = passing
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
 * Enter opens one. [marked]: the ring stays on it, else it is there for the keys only. [end]: free at the right. [usual], [few]:
 * see [postersIn]. [below]: after the posters.
 */
@Composable
internal fun <T> PosterGrid(
    items: List<T>, id: (T) -> Any, name: (T) -> String, place: GridPlace, state: LazyGridState, marked: Boolean, onClick: (Int) -> Unit, onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier, end: Dp = PageSide, usual: Dp = 190.dp, few: Int = 1, below: LazyGridScope.() -> Unit = {},
    poster: @Composable (item: T, ring: () -> Boolean, onClick: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val input = LocalInputModeManager.current
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    // The keys work at once.
    val above = LocalFocusManager.current
    LaunchedEffect(focus) { focus.requestFocus() }
    val all by rememberUpdatedState(items)
    val click by rememberUpdatedState(onClick)
    LazyVerticalGrid(
        columns = remember(usual, few) { Alike(usual, few) },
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
            val next = step(place.index.coerceAtMost(items.lastIndex), items.size, state.layoutInfo.maxSpan, to)
                // Above the grid is what is chosen from. (By itself the focus goes to what is over the grid's middle: the search.)
                ?: return@onKeyEvent to == FocusDirection.Up && above.moveFocus(FocusDirection.Previous)
            // After a click the ring would not be seen.
            input.requestInputMode(InputMode.Keyboard)
            place.go(next, passing = true)
            scope.launch { state.bringIn(next) }
            true
        }.focusRequester(focus).onFocusChanged { focused = it.isFocused }.focusTarget()
            .semantics { all.getOrNull(place.index)?.let { if (focused) contentDescription = name(it) } }
            .scrolls(state).fadesAtTop { if (state.canScrollBackward) 1f else 0f },
        state = state,
        contentPadding = PaddingValues(start = PageSide, end = end, top = RingRoom, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(GridGap),
        verticalArrangement = Arrangement.spacedBy(LineGap),
    ) {
        itemsIndexed(items, key = { _, item -> id(item) }, contentType = { _, _ -> "poster" }) { index, item ->
            val at by rememberUpdatedState(index)
            val ring = remember(place, marked) {
                // (Only the one it leaves and the one it comes to are drawn again.)
                val here by derivedStateOf { place.index == at };
                { here && (marked || focused && input.inputMode == InputMode.Keyboard) }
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

/** As many columns as [postersIn] says, all of the very same width. */
private class Alike(private val usual: Dp, private val few: Int) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = postersIn(availableSize.toDp().value, usual.value, few)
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
internal fun BlankTile(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Palette.Slate, PictureShape))

private const val BLANKS = 40

/** A title of a catalog. */
@Composable
internal fun TitlePoster(item: MetaPreview, onClick: () -> Unit, modifier: Modifier = Modifier, ring: () -> Boolean = NoRing, keys: Boolean = false) = TitlePoster(
    item.poster, item.name, item.kind, item.posterShape, onClick, modifier.asksAhead(item.kind, item.id), ring, asText = remember(item.poster, item.name, item.kind) { item.showsAsText() }, keys = keys, whileOver = { ArtAhead(item) },
)

private val NoRing = { false }

/**
 * A title's poster. Its name is said by a screen reader and shown under the mouse; a title without a picture has it in the
 * picture's place. [ring]: there is a line around it, asked for when it is drawn; under the mouse there always is one.
 * [watched]: how far, under the poster; null: nothing is ever there.
 */
@Composable
internal fun TitlePoster(
    picture: String?, name: String, kind: String, shape: PosterShape, onClick: () -> Unit, modifier: Modifier = Modifier, ring: () -> Boolean = NoRing,
    watched: Float? = null, asText: Boolean = picture.isNullOrBlank(),
    /** False: the grid it is in has the keys. */
    keys: Boolean = false,
    whileOver: @Composable () -> Unit = {},
    corner: @Composable BoxScope.() -> Unit = {},
) {
    val source = remember { MutableInteractionSource() }
    var failed by remember(picture) { mutableStateOf(false) }
    val text = asText || failed
    Column(modifier.focusProperties { canFocus = keys }.clickable(source, null, role = Role.Button, onClick = onClick).semantics { contentDescription = name }.handOverLink()) {
        Box(Modifier.fillMaxWidth().aspectRatio(Kinds.shape(kind, shape).ratio()).outlined(source, ring)) {
            Box(Modifier.matchParentSize().clip(PictureShape)) {
                if (text) NameTile(name, kind, picture.takeIf { !failed })
                else TitlePicture(kind, picture, name, shape, Modifier.fillMaxSize().clearAndSetSemantics { }, showTitle = false, onFailed = { failed = true })
            }
            corner()
            if (!text) Hint(name, source, whileOver = whileOver)
        }
        if (watched != null) WatchedLine(watched)
    }
}

/** Under a picture: how far it was watched. The room is there also when it was not, what stands beside it is as high. */
@Composable
internal fun WatchedLine(part: Float) {
    if (part > 0f) TimeLine({ part }, Modifier.padding(top = 10.dp)) else Spacer(Modifier.height(14.dp))
}

/** A white line a little outside of a picture: under the mouse, where the keys are, and when it is [chosen]. Only drawn. */
@Composable
internal fun Modifier.outlined(source: InteractionSource, chosen: () -> Boolean = NoRing): Modifier {
    val over = source.collectIsHoveredAsState()
    val focused = source.collectIsFocusedAsState()
    val input = LocalInputModeManager.current
    return drawWithContent {
        drawContent()
        if (!over.value && !chosen() && !(focused.value && input.inputMode == InputMode.Keyboard)) return@drawWithContent
        val line = 3.dp.toPx()
        val out = 4.dp.toPx() + line / 2
        drawRoundRect(
            Palette.Text, topLeft = Offset(-out, -out), size = Size(size.width + 2 * out, size.height + 2 * out), cornerRadius = CornerRadius(6.dp.toPx() + out), style = Stroke(line),
        )
    }
}

/** [behind]: what its addon calls a poster, for a file. */
@Composable
private fun NameTile(name: String, kind: String, behind: String?) {
    Box(Modifier.fillMaxSize().background(Palette.Slate).clearAndSetSemantics { }) {
        if (!behind.isNullOrBlank()) AsyncImage(imageModel(behind), contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.18f, modifier = Modifier.fillMaxSize())
        val icon = kindIcon(kind)
        if (icon != Ph.Film) Icon(icon, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.padding(14.dp).size(24.dp))
        Text(
            tileText(name), style = DeskText.Quality.copy(fontSize = 30.sp, lineHeight = 30.sp), color = Palette.Text, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, top = 44.dp, bottom = 14.dp),
        )
    }
}

/** What a title without a picture is. */
internal fun kindIcon(kind: String): ImageVector = when {
    Kinds.isForListening(kind) -> Ph.Listen
    Kinds.isOnAir(kind) || Kinds.isChannel(kind) -> Ph.Live
    else -> Ph.Film
}

/** What was scrolled away at the top goes softly into the page's colour, below a bar [bar] high. [part]: how much of that is to be seen. Only drawn. */
@Composable
internal fun Modifier.fadesAtTop(bar: Dp = 0.dp, part: Density.() -> Float): Modifier {
    val ground = LocalGround.current
    return drawWithContent {
        drawContent()
        val alpha = part()
        if (alpha <= 0f) return@drawWithContent
        val high = bar.toPx()
        val soft = 26.dp.toPx()
        val color = ground.color
        if (high > 0f) drawRect(color, size = Size(size.width, high), alpha = alpha)
        drawRect(Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), startY = high, endY = high + soft), Offset(0f, high), Size(size.width, soft), alpha)
    }
}
