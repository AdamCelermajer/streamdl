package dev.streamdl.app.ui.desk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Where on a page the keys were ([keepsFocus]). They are there again when one comes back to the page, and when the
 * window gets the keyboard back (the player had it, or another program). By itself Compose has forgotten it both times.
 */
@Stable
internal class KeptFocus(private val place: MutableState<String?>, private val input: InputModeManager) {
    /** What is to get the focus as soon as it is there. */
    internal var wanted: String? = place.value.takeIf { input.inputMode == InputMode.Keyboard }
        private set
    private var last: FocusRequester? = null
    private var isThere by mutableStateOf(false)

    internal fun came(name: String, focus: FocusRequester) {
        place.value = name
        wanted = null
        last = focus
        isThere = true
    }

    internal fun left(focus: FocusRequester) {
        if (last === focus) isThere = false
    }

    internal fun forget() {
        place.value = null
        wanted = null
        last = null
    }

    internal suspend fun follow(window: WindowInfo) {
        var away = false
        snapshotFlow { (window.isWindowFocused && !DeskKeys.elsewhere) to isThere }.collectLatest { (hasKeyboard, _) ->
            if (!hasKeyboard) {
                away = true
                return@collectLatest
            }
            if (away) {
                withFrameNanos { }
                away = false
                last?.let {
                    input.requestInputMode(InputMode.Keyboard)
                    runCatching { it.requestFocus() }
                }
            }
            // It went to something else in the window. (A window that loses the keyboard may take the focus away a moment before.)
            delay(300)
            if (!isThere) last = null
        }
    }
}

@Composable
internal fun rememberKeptFocus(): KeptFocus {
    val place = rememberSaveable { mutableStateOf<String?>(null) }
    val input = LocalInputModeManager.current
    val window = LocalWindowInfo.current
    val kept = remember { KeptFocus(place, input) }
    LaunchedEffect(kept, window) { kept.follow(window) }
    return kept
}

/** Before what takes the focus. [name]: no other of the page has it. */
@Composable
internal fun Modifier.keepsFocus(kept: KeptFocus, name: String): Modifier {
    val focus = remember { FocusRequester() }
    if (kept.wanted == name) LaunchedEffect(kept, name) {
        // (Before the first picture there is nothing that could take it.)
        withFrameNanos { }
        if (kept.wanted == name) runCatching { focus.requestFocus() }
    }
    return focusRequester(focus).onFocusChanged { if (it.isFocused) kept.came(name, focus) else kept.left(focus) }
}

/** Around the page: who goes on with the mouse does not find the keys anywhere afterwards. */
internal fun Modifier.forgetsFocus(kept: KeptFocus): Modifier = pointerInput(kept) {
    awaitPointerEventScope {
        while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) kept.forget()
    }
}
