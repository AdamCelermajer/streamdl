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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.forgetsFocus
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.rememberKeptFocus
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.discover.BlankPictureLine
import dev.streamdl.app.ui.discover.DeskHead
import dev.streamdl.app.ui.discover.LinesGap
import dev.streamdl.app.ui.discover.PosterLine
import dev.streamdl.app.ui.discover.fadesAtTop
import dev.streamdl.app.ui.icons.Close
import dev.streamdl.app.ui.icons.Ph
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
    Column(Modifier.fillMaxSize()) {
        val lately = recent.isNotEmpty() && state.rows.isEmpty() && !state.loading && !state.searched && state.error == null
        DeskHead("Search", atEnd = { if (lately) WordButton("Clear all", Ph.Delete, high = 44.dp) { onForget(null) } })
        when {
            state.rows.isNotEmpty() -> Rows(state, onOpen)
            // (That they are on their way is said in the field.)
            state.loading -> Column(Modifier.fillMaxSize().pulse(rememberPulse()).loading(), Arrangement.spacedBy(LinesGap)) { repeat(2) { BlankPictureLine() } }
            state.error != null -> MessageBox(Ph.Offline, "Search failed", detail = state.error, actionLabel = "Try again", onAction = onAgain)
            state.searched -> MessageBox(Ph.Search, "No results", detail = "Nothing matches \"${state.resultQuery}\" in your addons.")
            lately -> Recent(recent, onSearch, onForget)
            else -> MessageBox(Ph.Search, "Search movies and series")
        }
    }
}

@Composable
private fun Rows(state: SearchState, onOpen: (MetaPreview) -> Unit) {
    // A new query starts at the top; rows of the same query come in place. What both have stays as it is.
    val list = rememberLazyListState()
    LaunchedEffect(state.resultQuery) { list.scrollToItem(0) }
    // Back from a title that was opened with the keys: they go on from there.
    val kept = rememberKeptFocus()
    LazyColumn(
        Modifier.fillMaxSize().focusRequester(FirstFound).underTheField().forgetsFocus(kept).scrolls(list).fadesAtTop { if (list.canScrollBackward) 1f else 0f }, state = list,
        contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(LinesGap),
    ) { items(state.rows, key = { it.id }, contentType = { "row" }) { row -> PosterLine(row, kept, onOpen) } }
}

/** What was searched for lately: the field is empty again. */
@Composable
private fun Recent(searches: List<String>, onSearch: (String) -> Unit, onForget: (String?) -> Unit) {
    val list = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().underTheField().scrolls(list), state = list, contentPadding = PaddingValues(start = PageSide - 14.dp, end = PageSide, bottom = 40.dp)) {
        items(searches, key = { "s:$it" }) { search ->
            Row(
                Modifier.widthIn(max = 780.dp).fillMaxWidth().height(54.dp).then(if (search == searches.first()) Modifier.focusRequester(FirstFound) else Modifier).press(8.dp) {
                    TheField.requestFocus()
                    onSearch(search)
                }.padding(start = 14.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ph.Clock, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(22.dp))
                Text(search, style = DeskText.Body, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SquareButton(Ph.Close, "Remove $search", iconSize = 18.dp, tint = Palette.TextFaint) { onForget(search) }
            }
        }
    }
}
