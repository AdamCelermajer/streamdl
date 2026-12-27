package dev.streamdl.app.ui.desk

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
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
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * What opens over a page: from below, as far as a finger reaches. In a computer's window it is a box
 * in the middle, or with [side] a panel at the right edge, as high as the window.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, side: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val desk = LocalDesk.current
    if (desk == null || windowDp().width < 600) {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Palette.Night,
            contentColor = Palette.Text,
        ) { if (desk == null) content() else desk.Around { Column { content() } } }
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
                    color = Palette.Night, contentColor = Palette.Text, shadowElevation = 16.dp, border = BorderStroke(1.dp, Palette.Line),
                    shape = if (side) RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp) else MaterialTheme.shapes.large,
                ) {
                    Box(propagateMinConstraints = true) {
                        Column(Modifier.padding(top = 20.dp), content = content)
                        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopEnd) {
                            IconButton(onClick = leave, Modifier.padding(6.dp).size(40.dp)) { Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Palette.TextDim) }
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
