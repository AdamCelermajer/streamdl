package dev.streamdl.app.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay

/** A television: a remote with arrows in place of a finger. */
val onTv: Boolean get() = Platform.current.isTv

/** Where round buttons and actions begin, which have free room around them. With a remote all of a page begins at one line: what stands out to the left is what Left goes to, before the menu. */
val ButtonSide: Dp get() = if (onTv) PageSide else 4.dp

/** What the pages keep free at their sides, and above. More on a television, whose edges are the first thing to get lost. */
val PageSide: Dp get() = if (onTv) 56.dp else 20.dp
val PageTop: Dp get() = if (onTv) 28.dp else 8.dp

@OptIn(ExperimentalFoundationApi::class)
private class TopSpec(private val above: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        offset - above.coerceAtMost(containerSize - size).coerceAtLeast(0f)
}

/**
 * A page of rows, or a grid: the row the remote is on goes to the top, [above] below the edge. The usual place, a third
 * of the way down, leaves the lower half of the row before it over it.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun FromTop(above: Dp = 0.dp, content: @Composable () -> Unit) {
    if (!onTv) return content()
    val px = with(LocalDensity.current) { above.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(px) { TopSpec(px) }, content = content)
}

/** A heading with what is under it, in one: the remote brings all of it into view, not just what it is on. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun Titled(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (!onTv) return Column(modifier, content = content)
    // The row moves under the remote, which stays at its left end for as long as there is more to come.
    val px = with(LocalDensity.current) { PageSide.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(px) { TopSpec(px) }) {
        Column(modifier.wholeInView(), content = content)
    }
}

/** What has the remote in here comes into view with the whole of this, and with [above] over it. */
fun Modifier.wholeInView(above: Dp = 0.dp): Modifier = if (onTv) this then WholeElement(above) else this

private data class WholeElement(val above: Dp) : ModifierNodeElement<WholeNode>() {
    override fun create() = WholeNode(above)
    override fun update(node: WholeNode) { node.above = above }
}

private class WholeNode(var above: Dp) : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        bringIntoView {
            if (!isAttached) return@bringIntoView null
            val size = requireLayoutCoordinates().size
            Rect(0f, -with(requireDensity()) { above.toPx() }, size.width.toFloat(), size.height.toFloat())
        }
    }
}

/**
 * Where the remote is on a page. A page that opens puts it on what the page is for; one that is
 * come back to, on what it was left from.
 */
class RemotePlace internal constructor(private val saved: MutableState<String?>) {
    internal var asked = false
    internal var key: String?
        get() = saved.value
        set(value) { saved.value = value }
    /** One of its places has the remote now. */
    internal var held = false
    internal var turn by mutableIntStateOf(0)
}

/**
 * [keys]: the places of a list, in its order. When the one the remote is on leaves the list (deleted, finished), the
 * remote goes to the one that has moved up; [orElse]: where to when the list is empty.
 */
@Composable
fun RemoteStays(place: RemotePlace, keys: List<String>, orElse: String? = null) {
    if (!onTv) return
    val memory = remember(place) { object { var keys = keys; var heir: String? = null } }
    // Seen here and not after: once the line is off the screen nobody knows any more that the remote was on it.
    if (memory.keys != keys) {
        val at = memory.keys.indexOf(place.key)
        if (place.held && at >= 0 && place.key !in keys) memory.heir = keys.getOrNull(at.coerceAtMost(keys.lastIndex)) ?: orElse
        memory.keys = keys
    }
    LaunchedEffect(place, keys) {
        val heir = memory.heir ?: return@LaunchedEffect
        memory.heir = null
        withFrameNanos { }
        place.key = heir
        place.asked = false
        place.turn++
        repeat(4) { withFrameNanos { } }
        place.asked = true
    }
}

@Composable
fun rememberRemotePlace(vararg inputs: Any?): RemotePlace {
    val saved = rememberSaveable(*inputs) { mutableStateOf<String?>(null) }
    return remember(saved) { RemotePlace(saved) }
}

/** [first]: takes the remote when the page opens, and when what it was left from is gone. */
@Composable
fun Modifier.remotePlace(place: RemotePlace, key: String, first: Boolean = false): Modifier {
    if (!onTv) return this
    val requester = remember { FocusRequester() }
    LaunchedEffect(place, key, first, place.turn) {
        if (place.asked) return@LaunchedEffect
        val left = place.key
        if (left != key) {
            if (!first) return@LaunchedEffect
            if (left != null) delay(1_000)
        }
        withFrameNanos { }
        if (place.asked) return@LaunchedEffect
        place.asked = true
        requester.requestFocus()
    }
    return focusRequester(requester).onFocusChanged {
        if (it.hasFocus) place.held = true else if (place.key == key) place.held = false
        // (Not what has the focus by chance while the page comes back.)
        if (it.hasFocus && (place.asked || place.key == null)) {
            place.asked = true
            place.key = key
        }
    }
}

/**
 * The mark of the remote on something that is cut to [shape]. The theme's own has nearly square corners, which a round
 * button cuts off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun markIn(shape: Shape): Indication = if (onTv) remember(shape) { ripple(focusRingShape = shape) } else LocalIndication.current

/** Around a picture the remote is on. */
fun Modifier.remoteFrame(on: Boolean, shape: Shape, grows: Float = 1.05f): Modifier =
    if (!on) this else graphicsLayer { scaleX = grows; scaleY = grows }.border(3.dp, Palette.Text, shape)

/**
 * The bar a sheet is pulled by. Not on a television: it took the remote first, and there is
 * nothing to pull with. Its sheets take no gestures either: a list that scrolls to what has the
 * focus pulled the sheet off the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
fun sheetHandle(): (@Composable () -> Unit)? = if (onTv) null else ({ BottomSheetDefaults.DragHandle() })

/** The room the bar had, where there is none: the first thing in a sheet. */
@Composable
fun SheetTop() {
    if (onTv) Spacer(Modifier.height(20.dp))
}

/**
 * A description that opens and closes with a click. The mark of the remote would lie over its letters: they get bright
 * instead. And the remote only stops at it when there is more to read.
 */
@Composable
fun Foldable(text: String, style: TextStyle, lines: Int, expanded: Boolean, onClick: () -> Unit) {
    var more by remember(text) { mutableStateOf(false) }
    val touches = remember { MutableInteractionSource() }
    val stops = !onTv || more || expanded
    Text(
        text, style = style, color = if (touches.hasRemote()) Palette.Text else Palette.TextDim, maxLines = if (expanded) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) more = it.hasVisualOverflow },
        modifier = if (stops) Modifier.clickable(touches, if (onTv) null else LocalIndication.current, onClick = onClick) else Modifier,
    )
}

/** A text field keeps the arrows to itself, and a remote has nothing else to leave it with. */
@Composable
fun Modifier.leftByArrows(): Modifier {
    if (!onTv) return this
    val focus = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        val way = when (event.key) {
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionUp -> FocusDirection.Up
            else -> return@onPreviewKeyEvent false
        }
        event.type == KeyEventType.KeyDown && focus.moveFocus(way)
    }
}
