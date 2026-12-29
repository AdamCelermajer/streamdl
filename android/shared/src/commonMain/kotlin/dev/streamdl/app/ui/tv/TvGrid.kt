package dev.streamdl.app.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor

internal const val POSTERS_ACROSS = 7
internal val PosterGap = 13.dp

/** Where the posters pass under what stands above them. */
private val GridTop = 154.dp

private val GridFoot = Brush.verticalGradient(0f to Stage.Room.copy(alpha = 0f), 1f to Stage.Room.copy(alpha = 0.72f))

/**
 * A page of posters, seven across: they are the picture here. What the remote is on is said in one line above them, under
 * the kinds ([strip]) and what else there is to choose ([choices]).
 */
@Composable
internal fun TvGridPage(spotlight: Spotlight, strip: @Composable () -> Unit, choices: @Composable RowScope.() -> Unit, grid: @Composable () -> Unit) {
    val kinds = remember { FocusRequester() }
    CompositionLocalProvider(LocalSpotlight provides spotlight) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().padding(top = GridTop).clipToBounds()) {
                grid()
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp).background(GridFoot))
            }
            Row(
                Modifier.padding(start = TvSide - 12.dp, end = TvSide, top = 73.dp).fillMaxWidth().height(36.dp).onFocusChanged { if (it.hasFocus) spotlight.wanted = null }
                    .focusProperties { onEnter = { runCatching { kinds.requestFocus() } } }.focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).focusRequester(kinds)) { strip() }
                choices()
            }
            NameLine({ spotlight.shown?.front }, Modifier.padding(start = TvSide, end = TvSide, top = 122.dp))
        }
    }
}

/** Where the rows of a grid begin, and what is between them. */
internal val GridRoom = PaddingValues(start = 56.dp, end = 56.dp, top = 12.dp, bottom = 24.dp)

/** The remote's row stands right under the line. */
@Composable
internal fun GridFrom(content: @Composable () -> Unit) = FromTop(12.dp, content)

/** (It asks for the title itself: else all of the page would be composed again with every one.) */
@Composable
private fun NameLine(front: () -> Front?, modifier: Modifier) = Swap(front(), same = { _, _ -> false }, modifier.fillMaxWidth().height(32.dp), Alignment.CenterStart) {
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        val name = (if (it.onAir) channelName(it.name).name else it.name).uppercase()
        Text(name, Modifier.widthIn(max = 420.dp), style = posterFor(name, poster(30, 32)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Facts(it.facts, it.rating, soft = it.episode)
    }
}

/** Words in a line, one of them chosen: kinds, groups, seasons. */
@Composable
internal fun <T> TvStrip(options: List<T>, label: (T) -> String, isChosen: (T) -> Boolean, onChoose: (T) -> Unit, modifier: Modifier = Modifier, side: Dp = 0.dp) {
    val here = remember { FocusRequester() }
    val at = options.indexOfFirst(isChosen)
    LazyRow(
        modifier.focusProperties { onEnter = { runCatching { here.requestFocus() } } }.focusGroup(), rememberLazyListState((at - 2).coerceAtLeast(0)),
        contentPadding = PaddingValues(start = side, end = if (side > 0.dp) TvSide else 0.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(options) { i, option -> FilterChip(i == at, { onChoose(option) }, { Text(label(option), maxLines = 1) }, if (i == at) Modifier.focusRequester(here) else Modifier) }
    }
}

/** Until the posters are there. */
@Composable
internal fun BlankGrid() = Column(Modifier.fillMaxSize().padding(GridRoom).pulse(rememberPulse()).loading(), verticalArrangement = Arrangement.spacedBy(PosterGap)) {
    repeat(2) { Row(horizontalArrangement = Arrangement.spacedBy(PosterGap)) { repeat(POSTERS_ACROSS) { Blank(Modifier.size(110.dp, 165.dp)) } } }
}
