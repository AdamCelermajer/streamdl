package dev.streamdl.app.ui.desk

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

// What the screens do on a computer, where they are used with a mouse, keys and a large window. The
// screens are the same as everywhere: without a [Desk] every part of this package does what the
// screens do by touch.

/** What only a computer can supply. The desktop app sets it ([LocalDesk]). */
interface Desk {
    /** Around the pages, and again around what opens over them. */
    @Composable
    fun Around(content: @Composable () -> Unit)

    /** The key that goes back does [onBack] while this is shown. */
    @Composable
    fun OnBack(onBack: () -> Unit)

    /** The window over the whole screen. */
    val isFullScreen: Boolean
    fun toggleFullScreen()
}

/** Null: a touch screen. */
val LocalDesk = staticCompositionLocalOf<Desk?> { null }

/** What the keys ask of the page in front. */
object DeskKeys {
    private fun <T> asks() = MutableSharedFlow<T>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val searches = asks<Unit>()
    private val refreshes = asks<Unit>()
    private val places = asks<Int>()

    /** Ctrl+K, Ctrl+F or "/": to the search. */
    val search: SharedFlow<Unit> = searches

    /** F5 or Ctrl+R: what pulling down does by touch. */
    val refresh: SharedFlow<Unit> = refreshes

    /** Ctrl+1 and on: a place in the side bar, from 0. */
    val place: SharedFlow<Int> = places

    /** Something that covers the pages has the keys: the player. */
    var elsewhere by mutableStateOf(false)

    fun askSearch() = searches.tryEmit(Unit)
    fun askRefresh() = refreshes.tryEmit(Unit)
    fun askPlace(number: Int) = places.tryEmit(number)

    /** What can be scrolled now, the one in front last. */
    private val pages = ArrayList<ScrollableState>()
    internal fun shown(page: ScrollableState) = pages.add(page)
    internal fun gone(page: ScrollableState) = pages.remove(page)

    /** The page in front is moving. */
    internal val isScrolling: Boolean get() = pages.lastOrNull()?.isScrollInProgress == true

    /** Moves the page in front. False: there is none. */
    suspend fun scroll(move: PageMove): Boolean {
        val page = pages.lastOrNull() ?: return false
        when (move) {
            PageMove.Start -> page.toStart()
            PageMove.End -> page.toEnd()
            else -> page.animateScrollBy(page.length() * move.part)
        }
        return true
    }
}

/** [part]: of what is in sight. */
enum class PageMove(val part: Float) {
    LineUp(-0.12f), LineDown(0.12f), PageUp(-0.85f), PageDown(0.85f), Start(0f), End(0f)
}

private fun ScrollableState.length(): Int = when (this) {
    is LazyListState -> layoutInfo.viewportSize.height
    is LazyGridState -> layoutInfo.viewportSize.height
    is androidx.compose.foundation.ScrollState -> viewportSize
    else -> 0
}

private suspend fun ScrollableState.toStart() {
    when (this) {
        is LazyListState -> scrollToItem(0)
        is LazyGridState -> scrollToItem(0)
        is androidx.compose.foundation.ScrollState -> scrollTo(0)
    }
}

private suspend fun ScrollableState.toEnd() {
    when (this) {
        is LazyListState -> scrollToItem((layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
        is LazyGridState -> scrollToItem((layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
        is androidx.compose.foundation.ScrollState -> scrollTo(maxValue)
    }
}

/** [onAsk] each time the keys ask for [what] while this is shown. */
@Composable
internal fun <T> OnDeskKey(what: SharedFlow<T>, onAsk: suspend (T) -> Unit) {
    if (LocalDesk.current == null) return
    val now by rememberUpdatedState(onAsk)
    LaunchedEffect(what) { what.collect { now(it) } }
}

/** What one does to a button, in words. */
@Composable
internal fun press(): String = if (LocalDesk.current == null) "tap" else "click"

/** What is typed goes here as soon as it is shown. By touch the keyboard would come up unasked. */
@Composable
internal fun Modifier.hasFocusFirst(): Modifier {
    if (LocalDesk.current == null) return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    return focusRequester(focus)
}
