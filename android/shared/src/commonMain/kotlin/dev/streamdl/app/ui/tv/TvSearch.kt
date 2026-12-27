package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.RemoteStays
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.leftByArrows
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.search.SearchState
import dev.streamdl.app.ui.theme.Stage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Search on a television: the field and, under it, what fits what is in it, row by row as the addons answer. */
@Composable
internal fun TvSearch(
    state: SearchState, recent: List<String>, field: FocusRequester,
    onQuery: (String) -> Unit, onDone: () -> Unit, onRetry: () -> Unit, onOpen: (kind: String, id: String) -> Unit, onRecent: (String) -> Unit, onForget: (String?) -> Unit,
) {
    val found = state.rows.firstOrNull()?.items?.firstOrNull()?.front()
    val spotlight = rememberSpotlight(found, if (state.rows.isEmpty()) Plan.Dark else Plan.Search)
    LaunchedEffect(state.resultQuery) { spotlight.wanted = null }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val top = remember { FocusRequester() }
    // A new query starts at the top; rows of the same query come in place. (Not when the page is come back to.)
    var listed by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.resultQuery) {
        if (listed != state.resultQuery) list.scrollToItem(0)
        listed = state.resultQuery
    }
    val below by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 60 } }
    val front = LocalInFront.current
    LaunchedEffect(below, front) { if (front) Scene.menu = !below }
    DisposableEffect(Unit) { onDispose { Scene.menu = true } }
    if (below) MenuBackHandler {
        scope.launch {
            list.scrollToItem(0)
            withFrameNanos { }
            runCatching { top.requestFocus() }
        }
    }
    // A recent search is gone from the page as soon as it is chosen: the remote goes to what it finds, unless somebody used it.
    var chosenAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(chosenAt, state.rows.isNotEmpty()) {
        if (chosenAt == null || state.rows.isEmpty()) return@LaunchedEffect
        withFrameNanos { }
        if (chosenAt == Scene.presses) runCatching { top.requestFocus() }
        chosenAt = null
    }
    val remote = rememberRemotePlace(state.resultQuery)
    CompositionLocalProvider(LocalSpotlight provides spotlight) {
        Box(Modifier.fillMaxSize()) {
            when {
                state.rows.isNotEmpty() -> TvRows(list) {
                    items(state.rows, key = { it.id }, contentType = { "row" }) { row -> TitleRow(remember(row) { row.copy(title = row.title.replace(Dots, " from ")) }, list, remote, top.takeIf { row === state.rows.first() }, onOpen, takesRemote = false) }
                }
                state.loading -> Waiting()
                state.error != null -> Sentence("Search failed", state.error) { Button(onRetry, Modifier.padding(top = 20.dp)) { Text("Try again") } }
                state.searched -> Sentence("No results", "Nothing matches \"${state.resultQuery}\" in your addons.")
                recent.isNotEmpty() -> Recent(recent, { chosenAt = Scene.presses; onRecent(it) }, onForget)
            }
            val seen by animateFloatAsState(if (below) 0f else 1f, tween(160))
            TvField(state.query, onQuery, onDone, { state.rows.isNotEmpty() && runCatching { top.requestFocus() }.isSuccess }, !below, Modifier.padding(start = TvSide, top = 76.dp).graphicsLayer { alpha = seen }, field)
        }
    }
}

@Composable
private fun Sentence(title: String, detail: String?, action: @Composable () -> Unit = {}) = Column(Modifier.padding(start = TvSide, top = 160.dp, end = TvSide)) {
    Text(title, style = MaterialTheme.typography.headlineMedium)
    if (detail != null) Text(detail, Modifier.padding(top = 6.dp).widthIn(max = 480.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Read, maxLines = 4, overflow = TextOverflow.Ellipsis)
    action()
}

/** Addons that take their time: a row, where the first one will be. */
@Composable
private fun Waiting() {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        late = true
    }
    if (late) Row(Modifier.padding(start = TvSide, top = RowsTop + 45.dp).pulse(rememberPulse()).loading(), horizontalArrangement = Arrangement.spacedBy(14.dp)) { repeat(7) { Blank(Modifier.size(PosterWidth, 168.dp)) } }
}

/** The remote passes over it like over a key; OK opens it for writing, and with it the keyboard. [down]: goes to what was found. */
@Composable
internal fun TvField(
    query: String, onQuery: (String) -> Unit, onDone: () -> Unit, down: () -> Boolean, there: Boolean, modifier: Modifier, focus: FocusRequester,
    hint: String = "Movies, shows...", width: Dp = 420.dp, icon: ImageVector = House.search,
    /** What is written can hold keys: the keyboard must not learn it. */
    secret: Boolean = false,
) {
    val touches = remember { MutableInteractionSource() }
    val words = remember { MutableInteractionSource() }
    val writing by words.collectIsFocusedAsState()
    val on = touches.hasRemote() || writing
    // A page that opens empty is opened for writing.
    var open by remember { mutableStateOf(query.isEmpty()) }
    var wrote by remember { mutableStateOf(false) }
    LaunchedEffect(writing) {
        if (writing) wrote = true
        else if (wrote) {
            open = false
            wrote = false
        }
    }
    val style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = if (on) Stage.Ink else Stage.Paper)
    val write = {
        open = true
    }
    if (open) LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    Row(modifier.width(width).height(48.dp).lit(on, Stage.Rest, 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Lit(on) {
            Row(
                Modifier.weight(1f).fillMaxHeight().onPreviewKeyEvent { it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown && down() }
                    .focusProperties { canFocus = there && !open }.clickable(touches, null, onClickLabel = "Search", onClick = write),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.padding(start = 18.dp, end = 14.dp).size(22.dp), tint = if (on) Stage.Ink else Stage.Paper.copy(alpha = 0.72f))
                BasicTextField(
                    query, onQuery, Modifier.weight(1f).focusRequester(focus).focusProperties { canFocus = there && open }.leftByArrows().semantics { contentDescription = "Search" },
                    singleLine = true, textStyle = style, cursorBrush = SolidColor(Stage.Ink), interactionSource = words,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = !secret), keyboardActions = KeyboardActions(onSearch = {
                        onDone()
                        down()
                    }),
                    decorationBox = { text ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) Text(hint, style = style, color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1)
                            text()
                        }
                    },
                )
            }
        }
        if (query.isEmpty()) return@Row Spacer(Modifier.width(18.dp))
        val clear = remember { MutableInteractionSource() }
        val onClear = clear.hasRemote()
        Box(
            Modifier.padding(horizontal = 6.dp).size(36.dp).lit(onClear, corner = 18.dp).focusProperties { canFocus = there }.clickable(clear, null, role = Role.Button) {
                onQuery("")
                write()
            },
            contentAlignment = Alignment.Center,
        ) { Icon(House.close, "Clear", Modifier.size(20.dp), tint = if (on || onClear) Stage.Ink else Stage.Paper.copy(alpha = 0.75f)) }
    }
}

/** What was searched for lately. One is taken off the list by holding OK on it. */
@Composable
private fun Recent(searches: List<String>, onSearch: (String) -> Unit, onForget: (String?) -> Unit) = Column(Modifier.padding(start = TvSide, top = 148.dp)) {
    val remote = rememberRemotePlace()
    RemoteStays(remote, searches)
    Text("Recent searches", style = MaterialTheme.typography.titleLarge, color = Stage.Mid)
    LazyColumn(Modifier.padding(top = 10.dp).width(420.dp).fillMaxHeight(), contentPadding = PaddingValues(bottom = 40.dp)) {
        items(searches, key = { "s:$it" }) { search ->
            val touches = remember { MutableInteractionSource() }
            val on = touches.hasRemote()
            val menu = rememberRowMenu(remember(search) { listOf(RowAction("Remove", icon = House.close) { onForget(search) }, RowAction("Remove all", icon = House.close) { onForget(null) }) }, search)
            Row(
                Modifier.fillMaxWidth().height(48.dp).lit(on).remotePlace(remote, search).pressed(touches, menu) { onSearch(search) }.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Lit(on) {
                    Icon(House.clock, null, Modifier.size(20.dp), tint = shade(Stage.Dim))
                    Text(search, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = shade(Stage.Paper), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RowMenuPopup(menu)
            }
        }
    }
}
