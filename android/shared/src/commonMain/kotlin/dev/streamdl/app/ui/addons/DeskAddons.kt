package dev.streamdl.app.ui.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.ui.common.DragOrder
import dev.streamdl.app.ui.common.DragPlace
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.dragHandle
import dev.streamdl.app.ui.common.rememberDragOrder
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.handOverLink
import dev.streamdl.app.ui.desk.opensMenu
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.DeleteOutline
import dev.streamdl.app.ui.icons.DragHandle
import dev.streamdl.app.ui.icons.Extension
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.settings.PageHead
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/** The installed addons on a computer, in their order. [onAdd]: to the page with those to install. */
@Composable
internal fun DeskAddons(vm: AddonsViewModel, onAdd: () -> Unit) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    val known by vm.known.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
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
        PageHead("Addons") { DeskButton("Add addon", icon = Icons.Rounded.Add, onClick = onAdd) }
        if (known && installed.isEmpty()) MessageBox(Icons.Rounded.Extension, "No addons installed", compact = true)
        LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 24.dp)) {
            itemsIndexed(rows, key = { _, addon -> addon.transportUrl }) { index, addon ->
                DragPlace(drag, addon.transportUrl) {
                    // Its look while it is held is around the row: the row itself, with the mouse on it, must stay as it is.
                    val shape = RoundedCornerShape(8.dp)
                    val held = if (drag.held != addon.transportUrl) Modifier
                    else Modifier.shadow(12.dp, shape).background(Palette.SlateHigh, shape).border(1.dp, Palette.Amber.copy(alpha = 0.6f), shape)
                    Box(Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = 872.dp).then(held)) {
                        InstalledRow(addon, vm, working = addon.transportUrl in busy, drag = drag.takeIf { rows.size > 1 }, first = index == 0, last = index == rows.lastIndex, move = move)
                    }
                }
            }
        }
    }
}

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
            if (first) null else RowAction("Move up") { go(url, -1) },
            if (last) null else RowAction("Move down") { go(url, 1) },
            if (addon.configureUrl != null) RowAction("Configure") { vm.configure(addon, browser) } else null,
            if (!addon.`protected`) RowAction("Remove", danger = true) { vm.askRemove(addon) } else null,
        )
    }
    val menu = rememberRowMenu(actions)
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
                    event.opensMenu -> { if (!working && menu.hasActions) menu.open(); true }
                    else -> false
                }
            }
            .focusRequester(focus)
            .press(8.dp, label = "Show the addon") { vm.show(url, addon.host, addon) }
            .then(if (menu.hasActions && !working) Modifier.rightClick { menu.open(it) } else Modifier)
            .then(
                if (drag == null) Modifier
                else Modifier.dragHandle(drag, url).semantics {
                    customActions = listOf(CustomAccessibilityAction("Move up") { go(url, -1) }, CustomAccessibilityAction("Move down") { go(url, 1) })
                },
            )
            .heightIn(min = 54.dp).padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (drag != null) Box(Modifier.size(28.dp, 40.dp).handOverLink(), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DragHandle, contentDescription = null, tint = if (held) Palette.Amber else Palette.TextFaint, modifier = Modifier.size(18.dp))
        }
        Box {
            AddonPicture(addon, 40)
            RowMenuPopup(menu)
        }
        Column(Modifier.weight(1f)) {
            Text(addon.name, style = DeskText.Strong, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            AddonFacts(addon)
        }
        if (working) Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { SmallWait() }
        // Each kind of button has its own column.
        if (addon.configureUrl != null) SquareButton(Icons.Rounded.Settings, "Configure", tint = Palette.TextDim) { vm.configure(addon, browser) } else Spacer(Modifier.size(32.dp))
        if (!addon.`protected`) SquareButton(Icons.Rounded.DeleteOutline, "Remove", tint = Palette.TextDim, enabled = !working) { vm.askRemove(addon) } else Spacer(Modifier.size(32.dp))
    }
}

/** What it provides, and for what kind of titles. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddonFacts(addon: Addon, color: Color = Palette.TextFaint, style: TextStyle = DeskText.Small) {
    val facts = remember(addon) { listOf(addon.provides().joinToString(", ") { it.label }, addon.kindLabels().joinToString(", ")).filter { it.isNotEmpty() } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        facts.forEach { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
