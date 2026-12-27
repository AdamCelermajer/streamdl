package dev.streamdl.app.ui.search

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.discover.BlankTile
import dev.streamdl.app.ui.discover.PosterGap
import dev.streamdl.app.ui.discover.TitlePoster
import dev.streamdl.app.ui.discover.rowPosterWidth
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.theme.Palette

/** What was found: the arrow key goes there from the field. */
internal val FirstFound = FocusRequester()

/** The field in the bar at the top: the arrow key goes back there from the first row. */
internal val TheField = FocusRequester()

/** What is under the field: Down goes there and Up back. Beside and below it there is nothing more, and the arrow keys do not go on to the bar at the side. */
private fun Modifier.underTheField(): Modifier = focusProperties {
    onExit = {
        when (requestedFocusDirection) {
            FocusDirection.Up -> TheField.requestFocus()
            FocusDirection.Down, FocusDirection.Left, FocusDirection.Right -> cancelFocusChange()
        }
    }
}.focusGroup()

/** What the search in the bar at the top has found, on a computer: a row of posters for each catalog. */
@Composable
internal fun DeskSearch(
    state: SearchState, recent: List<String>, onSearch: (String) -> Unit, onForget: (String?) -> Unit, onAgain: () -> Unit, onOpen: (MetaPreview) -> Unit,
) {
    when {
        state.rows.isNotEmpty() -> Rows(state, onOpen)
        // (That they are on their way is said in the field.)
        state.loading -> Waiting()
        state.error != null -> MessageBox(Icons.Rounded.CloudOff, "Search failed", detail = state.error, actionLabel = "Try again", onAction = onAgain)
        state.searched -> MessageBox(Icons.Rounded.Search, "No results", detail = "Nothing matches \"${state.resultQuery}\" in your addons.")
        recent.isNotEmpty() -> Recent(recent, onSearch, onForget)
        else -> MessageBox(Icons.Rounded.Search, "Search movies and series")
    }
}

@Composable
private fun Rows(state: SearchState, onOpen: (MetaPreview) -> Unit) {
    // A new query starts at the top; rows of the same query come in place. What both have stays as it is.
    val list = rememberLazyListState()
    LaunchedEffect(state.resultQuery) { list.scrollToItem(0) }
    val width = rowPosterWidth()
    val input = LocalInputModeManager.current
    // Back from a title that was opened with the keys: they go on from there.
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val again = remember { FocusRequester() }
    val back = remember { last.takeIf { input.inputMode == InputMode.Keyboard } }
    LaunchedEffect(Unit) {
        if (back == null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { again.requestFocus() }
    }
    LazyColumn(Modifier.fillMaxSize().focusRequester(FirstFound).underTheField().scrolls(list), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
        items(state.rows, key = { it.id }, contentType = { "row" }) { row ->
            Text(
                row.title, style = DeskText.Head, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = PageSide, end = PageSide, top = 12.dp, bottom = 7.dp).semantics { heading() },
            )
            val wide = row.items.firstOrNull()?.posterShape == PosterShape.LANDSCAPE
            SideRow(
                contentPadding = PaddingValues(start = PageSide, end = PageSide, top = 5.dp, bottom = 8.dp), spacing = PosterGap,
                pictures = if (wide) width * WIDER * 9 / 16 else width * 1.5f,
            ) {
                items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
                    var focused by remember { mutableStateOf(false) }
                    TitlePoster(
                        item.poster, item.name, item.kind, item.posterShape, ring = { Palette.Amber.takeIf { focused && input.inputMode == InputMode.Keyboard } }, onClick = { onOpen(item) },
                        modifier = Modifier.width(if (item.posterShape == PosterShape.LANDSCAPE) width * WIDER else width).then(if (back == row.id + item.id) Modifier.focusRequester(again) else Modifier)
                            .onFocusChanged {
                                if (focused != it.isFocused) last = if (it.isFocused) row.id + item.id else last
                                focused = it.isFocused
                            },
                        year = item.year?.toString(), asText = remember(item.poster, item.name, item.kind) { item.showsAsText() }, keys = true,
                    )
                }
            }
        }
    }
}

/** A wide picture beside a poster. */
private const val WIDER = 1.72f

@Composable
private fun Waiting() {
    val light = rememberPulse()
    val width = rowPosterWidth()
    Column(Modifier.fillMaxSize().padding(start = PageSide, top = 12.dp).pulse(light).loading()) {
        BlankLine(DeskText.Head, 110.dp, Modifier.padding(bottom = 12.dp))
        Row(Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(PosterGap)) {
            repeat((windowDp().width / width.value).toInt()) { BlankTile(Modifier.width(width)) }
        }
    }
}

/** What was searched for lately: the field is empty again. */
@Composable
private fun Recent(searches: List<String>, onSearch: (String) -> Unit, onForget: (String?) -> Unit) {
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().underTheField().scrolls(list), state = list, contentPadding = PaddingValues(start = PageSide - 10.dp, end = PageSide, top = 6.dp, bottom = 24.dp)) {
        item(key = "label") {
            Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent", style = DeskText.Head, color = Palette.Text, modifier = Modifier.weight(1f))
                Text("Clear all", style = DeskText.Under, color = Palette.TextDim, modifier = Modifier.press { onForget(null) }.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
        items(searches, key = { "s:$it" }) { search ->
            Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().height(38.dp).then(if (search == searches.first()) Modifier.focusRequester(FirstFound) else Modifier).press {
                    TheField.requestFocus()
                    onSearch(search)
                }.padding(start = 10.dp, end = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(17.dp))
                Text(search, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SquareButton(Icons.Rounded.Close, "Remove $search", iconSize = 16.dp, tint = Palette.TextFaint) { onForget(search) }
            }
        }
    }
}
