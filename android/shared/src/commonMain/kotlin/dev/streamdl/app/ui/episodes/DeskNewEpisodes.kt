package dev.streamdl.app.ui.episodes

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.ListWidth
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.discover.DeskHead
import dev.streamdl.app.ui.discover.HeadSelect
import dev.streamdl.app.ui.discover.PictureShape
import dev.streamdl.app.ui.discover.fadesAtTop
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock

/** Every new episode of the library's series, by day, on a computer. */
@Composable
internal fun DeskNewEpisodes(state: NewEpisodesState, online: Boolean, onRefresh: () -> Unit, onOpen: (kind: String, id: String) -> Unit) {
    val list = rememberLazyListState()
    val now = remember(state.episodes) { Clock.System.now() }
    var out by rememberSaveable(state.loading) { mutableStateOf(episodeDays(state.episodes, true, now, DeviceOffset).isNotEmpty()) }
    val days = remember(state.episodes, out) { episodeDays(state.episodes, out, now, DeviceOffset) }
    Column(Modifier.fillMaxSize()) {
        DeskHead("New episodes") {
            if (state.episodes.isNotEmpty()) HeadSelect(if (out) "Out now" else "Coming up", name = "Show") {
                listOf(MenuLine("Out now", chosen = out) { out = true }, MenuLine("Coming up", chosen = !out) { out = false })
            }
        }
        RefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                state.loading -> LoadingBox()
                state.episodes.isEmpty() && state.error != null -> MessageBox(
                    Ph.Offline, if (online) "Could not load the new episodes" else "You are offline", detail = state.error, actionLabel = "Try again", onAction = onRefresh,
                )
                state.episodes.isEmpty() -> MessageBox(Ph.Clock, "No new episodes")
                days.isEmpty() -> MessageBox(Ph.Clock, if (out) "Nothing came out in the last month" else "No dates announced yet")
                else -> LazyColumn(
                    Modifier.fillMaxSize().scrolls(list).fadesAtTop { if (list.canScrollBackward) 1f else 0f }, state = list, contentPadding = PaddingValues(start = PageSide - 16.dp, end = PageSide, bottom = 40.dp),
                ) {
                    days.forEach { day ->
                        item(key = day.label, contentType = "day") { Text(day.label, style = DeskText.Head, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp)) }
                        items(day.episodes, key = { "${it.metaId}|${it.videoId}" }, contentType = { "episode" }) { e -> Line(e, onClick = { open(e, onOpen) }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Line(e: CalendarEpisode, onClick: () -> Unit) {
    Row(
        Modifier.widthIn(max = ListWidth).fillMaxWidth().press(8.dp, onClick = onClick).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeArtwork(e.thumbnail, e.poster, e.name, Modifier.width(208.dp).height(117.dp).clip(PictureShape).alpha(if (e.watched) 0.45f else 1f), showTitle = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(e.name, style = DeskText.Head, color = if (e.watched) Palette.TextDim else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = listOfNotNull(episodeCode(e.season, e.episode), e.title.ifBlank { null }).joinToString("  ")
            if (line.isNotEmpty()) Text(line, style = DeskText.Small, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (e.watched) Icon(Ph.Check, contentDescription = "Watched", tint = Palette.TextDim, modifier = Modifier.size(24.dp))
    }
}
