package dev.streamdl.app.ui.desk

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.streamdl.app.ui.common.AlertDialog
import dev.streamdl.app.ui.common.ModalBottomSheet
import dev.streamdl.app.ui.common.SheetTop
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.sheetHandle
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.settings.WordOnly
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * What opens over a page: from below, as far as a finger reaches. In a computer's window it is a box
 * in the middle, or with [side] a panel at the right edge, as high as the window. On a television it is always at the right
 * ([top]: with the room that the handle of a phone has).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, side: Boolean = false, top: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val desk = LocalDesk.current
    if (desk == null || windowDp().width < 600) {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetGesturesEnabled = !onTv, dragHandle = sheetHandle(),
            containerColor = Palette.Night,
            contentColor = Palette.Text,
        ) {
            if (top) SheetTop()
            if (desk == null) content() else desk.Around { Column { content() } }
        }
        return
    }
    val close by rememberUpdatedState(onClose)
    val scope = rememberCoroutineScope()
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
    val leave: () -> Unit = {
        scope.launch {
            shown.animateTo(0f, tween(120))
            close()
        }
    }
    Dialog(onDismissRequest = leave, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        desk.Around {
            Box(
                // The dialog is as large as the window: a click beside the panel closes it.
                Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { leave() } }.arrowKeysMoveFocus(),
                contentAlignment = if (side) Alignment.CenterEnd else Alignment.Center,
            ) {
                Surface(
                    Modifier
                        .graphicsLayer {
                            alpha = shown.value
                            if (side) translationX = (1 - shown.value) * 48.dp.toPx() else translationY = (1 - shown.value) * 16.dp.toPx()
                        }
                        .then(if (side) Modifier.widthIn(max = 540.dp).fillMaxWidth().fillMaxHeight() else Modifier.padding(24.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = (windowDp().height * 0.86f).dp))
                        .pointerInput(Unit) { detectTapGestures { } },
                    color = Palette.Slate, contentColor = Palette.Text, shadowElevation = 16.dp, shape = if (side) RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp) else RoundedCornerShape(12.dp),
                ) {
                    Box(propagateMinConstraints = true) {
                        Column(Modifier.padding(top = 20.dp), content = content)
                        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopEnd) {
                            SquareButton(Ph.Close, "Close", Modifier.padding(8.dp), tint = Palette.TextDim, onClick = leave)
                        }
                    }
                }
            }
        }
    }
}

/** What the first line of a [Sheet] leaves free at its end for the button that closes it. */
@Composable
fun closeRoom(): Dp = if (LocalDesk.current == null || windowDp().width < 600) 0.dp else 32.dp

/** A small window that asks: [yes] does [run], [no] is the way out. [danger]: it throws something away. */
@Composable
internal fun Question(title: String, text: String?, yes: String, no: String, danger: Boolean, onClose: () -> Unit, run: () -> Unit) {
    val desk = LocalDesk.current
    if (desk == null) {
        AlertDialog(
            onDismissRequest = onClose, title = { Text(title) }, text = text?.let { { Text(it) } }, containerColor = Palette.Slate,
            confirmButton = { TextButton(onClick = { run(); onClose() }) { if (danger) Text(yes, color = shade(Palette.Rose)) else Text(yes) } },
            dismissButton = { TextButton(onClick = onClose) { Text(no, color = shade(Palette.TextDim)) } },
        )
        return
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        desk.Around {
            Surface(Modifier.padding(24.dp).widthIn(max = 460.dp).arrowKeysMoveFocus(), color = Palette.Slate, contentColor = Palette.Text, shape = RoundedCornerShape(12.dp), shadowElevation = 16.dp) {
                Column(Modifier.padding(start = 26.dp, end = 26.dp, top = 24.dp, bottom = 22.dp)) {
                    Text(title, style = DeskText.Head)
                    if (text != null) Text(text, style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(top = 8.dp))
                    // The keys are on the way out first.
                    Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        WordOnly(no, Modifier.hasFocusFirst().padding(horizontal = 12.dp), color = Palette.TextDim, onClick = onClose)
                        DeskButton(yes, Modifier.height(44.dp), main = true) {
                            run()
                            onClose()
                        }
                    }
                }
            }
        }
    }
}
