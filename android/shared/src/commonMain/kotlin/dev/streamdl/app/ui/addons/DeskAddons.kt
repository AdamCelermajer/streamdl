package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.ui.common.DragOrder
import dev.streamdl.app.ui.common.DragPlace
import dev.streamdl.app.ui.common.dragHandle
import dev.streamdl.app.ui.common.rememberDragOrder
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.pressWithMenu
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.settings.LinesPage
import dev.streamdl.app.ui.settings.PageHead
import dev.streamdl.app.ui.settings.hairBelow
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/** The installed addons on a computer, in their order. [onAdd]: to the page with those to install. */
@Composable
internal fun DeskAddons(vm: AddonsViewModel, onAdd: () -> Unit) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    val known by vm.known.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val mayChange by vm.mayChange.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drag = rememberDragOrder(list, installed.map { it.transportUrl }, vm::arrange)
    val rows = drag.order?.let { order -> arranged(installed, order) { it.transportUrl } } ?: installed
    // By one place, from the keys or the menu. False: it is at the end.
    val move: (String, Int) -> Boolean = { url, by ->
        val order = moved(vm.installed.value.map { it.transportUrl }, url, by)
        if (order == null) false
        else {
            // Else the list goes along with its first row when that is the one that moves.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            vm.arrange(order)
            scope.launch { list.bringIn(url, order.indexOf(url)) }
            true
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageHead("Addons", Modifier.widthIn(max = LinesPage)) { if (mayChange) DeskButton("Add addon", icon = Ph.Add, main = true, onClick = onAdd) }
        if (known && installed.isEmpty()) Text("No addons installed", style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(start = PageSide, top = 26.dp))
        // (In the space beside the page are the dots by which one is dragged.)
        LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(start = PageSide - Dots, end = PageSide - RowEnd, top = 16.dp, bottom = 24.dp)) {
            itemsIndexed(rows, key = { _, addon -> addon.transportUrl }) { index, addon ->
                DragPlace(drag, addon.transportUrl) {
                    // Its look while it is held is around the row: the row itself, with the mouse on it, must stay as it is.
                    val shape = RoundedCornerShape(8.dp)
                    val look = if (drag.held == addon.transportUrl) Modifier.shadow(12.dp, shape).background(Palette.Slate, shape)
                    else if (index < rows.lastIndex) Modifier.hairBelow(start = Dots, end = RowEnd) else Modifier
                    Box(Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = LinesPage - PageSide * 2 + Dots + RowEnd).then(look)) {
                        InstalledRow(addon, vm, working = addon.transportUrl in busy, drag = drag.takeIf { mayChange && rows.size > 1 }, first = !mayChange || index == 0, last = !mayChange || index == rows.lastIndex, move = move)
                    }
                }
            }
        }
    }
}

/** What a line has before and after what stands in the page's columns. */
private val Dots = 36.dp
private val RowEnd = 9.dp

/** Scrolls as little as shows all of the row with [key], which is on its way to the place [index]. */
private suspend fun LazyListState.bringIn(key: String, index: Int) {
    repeat(2) { withFrameNanos { } }
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return animateScrollToItem(index)
    val above = row.offset - layoutInfo.viewportStartOffset
    val below = row.offset + row.size - layoutInfo.viewportEndOffset
    if (above < 0) animateScrollBy(above.toFloat()) else if (below > 0) animateScrollBy(below.toFloat())
}

/** A click shows the addon. It is dragged with the mouse from anywhere on it; Alt with the arrow keys, or its menu, moves it by one place. */
@Composable
private fun InstalledRow(addon: Addon, vm: AddonsViewModel, working: Boolean, drag: DragOrder?, first: Boolean, last: Boolean, move: (String, Int) -> Boolean) {
    val browser = LocalUriHandler.current
    val url = addon.transportUrl
    val held = drag?.held == url
    val go by rememberUpdatedState(move)
    val actions = remember(addon, first, last) {
        listOfNotNull(
            if (first) null else MenuLine("Move up") { go(url, -1) },
            if (last) null else MenuLine("Move down") { go(url, 1) },
            if (addon.configureUrl != null) MenuLine("Configure") { vm.configure(addon, browser) } else null,
            if (!addon.`protected`) MenuLine("Remove", danger = true) { vm.askRemove(addon) } else null,
        )
    }
    // The ring is seen on the row that moves, also after a click.
    val input = LocalInputModeManager.current
    val focus = remember { FocusRequester() }
    val focuses = LocalFocusManager.current
    val step: (Int) -> Boolean = { by ->
        if (input.inputMode != InputMode.Keyboard) {
            input.requestInputMode(InputMode.Keyboard)
            // The focus a click has left here is not told to the ring: it is taken anew.
            focuses.clearFocus()
            focus.requestFocus()
        }
        go(url, by)
        true
    }
    Row(
        Modifier.fillMaxWidth()
            .onKeyEvent { event ->
                when {
                    event.type != KeyEventType.KeyDown -> false
                    event.isAltPressed && event.key == Key.DirectionUp -> step(-1)
                    event.isAltPressed && event.key == Key.DirectionDown -> step(1)
                    else -> false
                }
            }
            .focusRequester(focus)
            .pressWithMenu({ if (working) emptyList() else actions }, 8.dp, label = "Show the addon") { vm.show(url, addon.host, addon) }
            .then(
                if (drag == null) Modifier
                else Modifier.dragHandle(drag, url).semantics {
                    customActions = listOf(CustomAccessibilityAction("Move up") { go(url, -1) }, CustomAccessibilityAction("Move down") { go(url, 1) })
                },
            )
            .heightIn(min = 68.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Dots, 44.dp).then(if (drag == null) Modifier else Modifier.handOverLink()), contentAlignment = Alignment.Center) {
            if (drag != null) Icon(Ph.Drag, contentDescription = null, tint = if (held) Palette.Text else Palette.TextFaint, modifier = Modifier.size(22.dp))
        }
        AddonPicture(addon, 44)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(addon.name, style = DeskText.Strong.copy(fontSize = 18.sp), color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AddonFacts(addon)
        }
        if (working) Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { SmallWait() }
        // Each kind of button has its own column.
        if (addon.configureUrl != null) SquareButton(Ph.Settings, "Configure", tint = Palette.TextDim) { vm.configure(addon, browser) } else Spacer(Modifier.size(42.dp))
        if (!addon.`protected`) SquareButton(Ph.Delete, "Remove", tint = Palette.TextDim, enabled = !working) { vm.askRemove(addon) } else Spacer(Modifier.size(42.dp))
    }
}

/** What it provides, and for what kind of titles. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddonFacts(addon: Addon, color: Color = Palette.TextDim, style: TextStyle = DeskText.Small) {
    val facts = remember(addon) { listOf(addon.provides().joinToString(", ") { it.label }, addon.kindLabels().joinToString(", ")).filter { it.isNotEmpty() } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        facts.forEach { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
