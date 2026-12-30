package dev.streamdl.app.ui.episodes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.RemoteStays
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.tv.ClockText
import dev.streamdl.app.ui.tv.FilmRow
import dev.streamdl.app.ui.tv.MenuFoot
import dev.streamdl.app.ui.tv.Plan
import dev.streamdl.app.ui.tv.RowsFrom
import dev.streamdl.app.ui.tv.RowsHeading
import dev.streamdl.app.ui.tv.RowsWide
import dev.streamdl.app.ui.tv.Show
import dev.streamdl.app.ui.tv.TopFade
import dev.streamdl.app.ui.tv.TvSide
import dev.streamdl.app.ui.tv.episodeWords
import kotlin.time.Clock

/** The episodes of the library's series by day: what is out, or what is to come. */
@Composable
internal fun TvNewEpisodes(state: NewEpisodesState, online: Boolean, onRetry: () -> Unit, onOpen: (kind: String, id: String) -> Unit) = Box(Modifier.fillMaxSize()) {
    Show(null, Plan.Dark)
    if (state.loading) return@Box LoadingBox()
    if (state.episodes.isEmpty()) {
        if (state.error != null) MessageBox(House.offline, if (online) "Could not load the new episodes" else "You are offline", detail = asSentence(state.error).takeIf { online }, actionLabel = "Try again", onAction = onRetry)
        else MessageBox(House.clock, "No new episodes")
        return@Box
    }
    val now = remember(state.episodes) { Clock.System.now() }
    var out by rememberSaveable { mutableStateOf(episodeDays(state.episodes, true, now, DeviceOffset).isNotEmpty()) }
    val days = remember(state.episodes, out) { episodeDays(state.episodes, out, now, DeviceOffset) }
    val remote = rememberRemotePlace()
    val list = rememberLazyListState()
    LaunchedEffect(out) { list.scrollToItem(0) }
    RemoteStays(remote, remember(days) { days.flatMap { it.episodes }.map { it.key } })
    ClockText(Modifier.align(Alignment.TopEnd).padding(end = TvSide, top = 28.dp))
    Column(Modifier.padding(start = TvSide, top = 88.dp).width(230.dp)) {
        Text("New episodes", style = MaterialTheme.typography.headlineLarge, maxLines = 2)
        Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((label, value) in listOf("Out now" to true, "Coming up" to false)) FilterChip(selected = out == value, onClick = { out = value }, label = { Text(label, maxLines = 1) })
        }
    }
    if (days.isEmpty()) Text(if (out) "Nothing came out in the last month." else "No dates announced yet.", Modifier.padding(start = RowsFrom + 20.dp, top = 96.dp), style = MaterialTheme.typography.bodyLarge, color = Stage.Mid)
    val first = days.firstOrNull()?.episodes?.firstOrNull()
    FromTop(46.dp) {
        LazyColumn(Modifier.padding(start = RowsFrom, top = MenuFoot).width(RowsWide).fillMaxHeight().focusRestorer(), list, contentPadding = PaddingValues(top = 12.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            days.forEachIndexed { i, day ->
                item(key = day.label, contentType = "day") { RowsHeading(day.label, first = i == 0) }
                items(day.episodes, key = { it.key }, contentType = { "film" }) { e ->
                    FilmRow(
                        e.thumbnail, e.poster, e.name, listOfNotNull(episodeWords(e.season, e.episode), e.title.ifBlank { null }).joinToString("  "), if (e.watched) "Watched" else null, null, House.right, "Open",
                        Modifier.remotePlace(remote, e.key, first = e === first), rememberRowMenu(emptyList()),
                    ) { open(e, onOpen) }
                }
            }
        }
    }
    TopFade(list, RowsFrom - 30.dp, MenuFoot, RowsWide + 60.dp)
}
