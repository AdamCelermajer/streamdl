package dev.streamdl.app.ui.episodes

import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.RefreshBox
import dev.streamdl.app.ui.desk.rowWidth
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.rememberPartLight
import dev.streamdl.app.ui.desk.lightsUp
import dev.streamdl.app.ui.desk.clickable
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.sideRoom
import dev.streamdl.app.ui.desk.ListWidth
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.addons.LinkedVideo
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.PullableMessage
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.SectionLabel
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.icons.CheckCircle
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.Stage
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NewEpisodesState(
    val loading: Boolean = true,
    val episodes: List<CalendarEpisode> = emptyList(),
    val refreshing: Boolean = false,
    /** Nothing could be loaded, now or earlier. */
    val error: String? = null,
)

/** The episodes of the library's series by date (`StreamCore.calendar`). */
class NewEpisodesViewModel : ViewModel() {
    private val _state = MutableStateFlow(NewEpisodesState())
    val state: StateFlow<NewEpisodesState> = _state

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            // What was found the last time is there at once; the addons are asked behind it.
            val saved = core.savedCalendar()
            if (saved.isNotEmpty()) _state.update { it.copy(loading = false, episodes = saved) }
            launch { load(refresh = false) }
            core.events.filter { it is CoreEvent.LibraryChanged || it is CoreEvent.AccountChanged }.collectLatest {
                // Another title, a watched mark. They come in bunches.
                delay(700)
                load(refresh = false)
            }
        }
    }

    private suspend fun load(refresh: Boolean) {
        try {
            val episodes = CoreProvider.await().calendar(refresh)
            _state.update { it.copy(loading = false, episodes = episodes, error = null) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _state.update { it.copy(loading = false, error = t.userMessage()) }
        }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                load(refresh = true)
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }
}

internal val CalendarEpisode.key: String get() = "$metaId|$videoId"

internal val DeviceOffset = UtcOffset { Platform.current.utcOffsetSeconds(it) }

/** Opens the title's page at the episode, with its list of streams if it is out. */
internal fun open(e: CalendarEpisode, onOpen: (kind: String, id: String) -> Unit) {
    TitleCache.tapped(
        LibraryItem(
            id = e.metaId, kind = e.kind, name = e.name, poster = e.poster, posterShape = e.posterShape, videoId = null, season = null,
            episode = null, positionMs = 0, durationMs = 0, progress = 0f, lastWatched = null,
        ),
    )
    AppLinks.video.value = LinkedVideo(e.metaId, e.videoId, streams = e.isOut(Clock.System.now()))
    onOpen(e.kind, e.metaId)
}

/** Out and coming episodes in short, for the Library. Nothing when there are none. */
@Composable
fun NewEpisodesRow(state: NewEpisodesState, onOpen: (kind: String, id: String) -> Unit, onSeeAll: () -> Unit) {
    val cards = remember(state.episodes) { episodeCards(state.episodes, Clock.System.now(), DeviceOffset) }
    Column {
        SectionLabel("New episodes") { TextButton(onClick = onSeeAll) { Text("See all") } }
        val width = rowWidth(176.dp)
        SideRow(pictures = width * 9 / 16) {
            items(cards, key = { it.episode.key }, contentType = { "episode" }) { card -> Card(card, width, onClick = { open(card.episode, onOpen) }) }
        }
    }
}

/** There is something for [NewEpisodesRow] or its "See all". */
fun NewEpisodesState.hasCards(): Boolean = episodeCards(episodes, Clock.System.now(), DeviceOffset).isNotEmpty()

@Composable
private fun Card(card: EpisodeCard, width: Dp, onClick: () -> Unit) {
    val e = card.episode
    val light = rememberPartLight()
    Column(Modifier.width(width).clip(MaterialTheme.shapes.small).clickable(light, onClick)) {
        EpisodeArtwork(e.thumbnail, e.poster, e.name, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small).lightsUp(light), showTitle = false)
        Text(
            card.day, style = MaterialTheme.typography.labelSmall, color = if (card.out) Palette.Amber else Palette.TextDim,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
        )
        Text(e.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val more = if (card.more > 0) "+${card.more} more" else null
        Text(
            listOfNotNull(episodeCode(e.season, e.episode) ?: e.title.ifBlank { null }, more).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "See all": every episode of the library's series, by day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewEpisodesScreen(
    app: AppViewModel,
    onOpen: (kind: String, id: String) -> Unit,
    onBack: () -> Unit,
    vm: NewEpisodesViewModel = viewModel { NewEpisodesViewModel() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    if (LocalDesk.current != null) return DeskNewEpisodes(state, online, vm::refresh, onOpen)
    if (onTv) return TvNewEpisodes(state, online, vm::refresh, onOpen)
    Column(Modifier.fillMaxSize()) {
        val list = rememberLazyListState()
        val side = sideRoom(ListWidth)
        ScreenHeader("New episodes", Modifier.padding(horizontal = side), onBack = onBack)
        if (state.loading) {
            LoadingBox()
            return@Column
        }
        val now = remember(state.episodes) { Clock.System.now() }
        var out by rememberSaveable { mutableStateOf(episodeDays(state.episodes, true, now, DeviceOffset).isNotEmpty()) }
        val days = remember(state.episodes, out) { episodeDays(state.episodes, out, now, DeviceOffset) }
        if (state.episodes.isNotEmpty()) {
            Row(Modifier.padding(horizontal = side + PageSide), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, value) in listOf("Out now" to true, "Coming up" to false)) {
                    FilterChip(
                        selected = out == value, onClick = { out = value }, label = { Text(label) },
                        colors = amberChip(),
                    )
                }
            }
        }
        RefreshBox(isRefreshing = state.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
            when {
                state.episodes.isEmpty() && state.error != null -> PullableMessage(
                    Icons.Rounded.CloudOff, if (online) "Could not load the new episodes" else "You are offline",
                    detail = state.error, actionLabel = "Try again", onAction = vm::refresh,
                )
                state.episodes.isEmpty() -> PullableMessage(
                    Icons.Rounded.Schedule, "No new episodes",
                )
                days.isEmpty() -> PullableMessage(
                    Icons.Rounded.Schedule, if (out) "Nothing came out in the last month" else "No dates announced yet",
                )
                else -> LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(start = side, end = side, bottom = 24.dp)) {
                    days.forEach { day ->
                        item(key = day.label, contentType = "day") { SectionLabel(day.label) }
                        items(day.episodes, key = { it.key }, contentType = { "episode" }) { e -> EpisodeLine(e, onClick = { open(e, onOpen) }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeLine(e: CalendarEpisode, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = PageSide, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeArtwork(e.thumbnail, e.poster, e.name, Modifier.width(112.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small), showTitle = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(e.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val line = listOfNotNull(episodeCode(e.season, e.episode), e.title.ifBlank { null }).joinToString(" · ")
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (e.watched) Icon(Icons.Rounded.CheckCircle, contentDescription = "Watched", tint = Palette.Amber)
    }
}

/** On a poster's corner: this many episodes came out since the title was looked at last. */
@Composable
fun NewMark(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    if (onTv) return Box(modifier.padding(6.dp).size(26.dp).clip(RoundedCornerShape(50)).background(Stage.Room), contentAlignment = Alignment.Center) {
        Text("$count", style = MaterialTheme.typography.labelMedium, color = Stage.Lamp, maxLines = 1, modifier = Modifier.semantics { contentDescription = newEpisodesText(count) })
    }
    Box(modifier.padding(5.dp).clip(RoundedCornerShape(50)).background(Palette.Amber).padding(horizontal = 7.dp, vertical = 2.dp)) {
        Text(
            "$count new", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Palette.Ink, maxLines = 1,
            modifier = Modifier.semantics { contentDescription = newEpisodesText(count) },
        )
    }
}

fun newEpisodesText(count: Int): String = if (count == 1) "1 new episode" else "$count new episodes"
