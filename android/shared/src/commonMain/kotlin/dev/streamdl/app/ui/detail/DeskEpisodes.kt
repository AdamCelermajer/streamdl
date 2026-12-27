package dev.streamdl.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.Select
import dev.streamdl.app.ui.desk.TimeLine
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.pressWithMenu
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.episodes.EpisodeDate
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.Bar
import dev.streamdl.app.ui.streams.DeskArrow
import dev.streamdl.app.ui.streams.FADE
import dev.streamdl.app.ui.streams.MenuText
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.streams.endsInGround
import dev.streamdl.app.ui.streams.whole
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlinx.coroutines.flow.map

// The episodes of a series at the right of its page on a computer: the seasons in words, and a row for each episode.

@Composable
internal fun DeskEpisodes(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, list: LazyListState, last: String?, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Back from its streams: the keys go on where they were.
    val back = remember { FocusRequester() }
    var giveBack by remember { mutableStateOf(last != null) }
    val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val downloads by rememberDownloads(app, meta.id) { it.metaId == meta.id }
    val queued = remember(downloads) { downloads.associateBy { it.videoId } }
    val files by app.offlineFiles.collectAsStateWithLifecycle()
    val picking by app.picking.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    // Drawn once for all rows.
    val arrowIcon = rememberVectorPainter(Ph.Download)
    val wide = wideTitle()
    Column(modifier) {
        Bar {
            Box(Modifier.weight(1f)) { if (state.seasons.isEmpty()) Text("${state.episodes.size} episodes", style = DeskText.Head) else Seasons(vm, app, state.seasons, state.season) }
            if (!state.fromDevice) WholeSeason(app, meta, state, queued, files, picking)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().endsInGround().scrolls(list), state = list, contentPadding = PaddingValues(bottom = FADE)) {
            items(state.episodes, key = { it.id }, contentType = { "episode" }) { video ->
                if (giveBack && video.id == last) LaunchedEffect(Unit) {
                    giveBack = false
                    if (byKeys) back.requestFocus()
                }
                val file = files[offlineKey(meta.id, video.id)]
                val item = queued[video.id]
                val date = state.dates[video.id]
                val notOut = date?.notOut == true
                val target = { targetOf(meta, video) }
                val download = {
                    app.smartDownload(target().snapshot, meta.runtime) { reason ->
                        // The user picks one then, unless the streams of another are looked at.
                        val said = reason ?: "No streams were found."
                        if (streams.state.value.target == null) streams.open(target(), notice = said) else app.say("${episodeCode(video.season, video.episode) ?: video.title} was not downloaded. $said")
                    }
                }
                val play = { if (file != null) PlayerLauncher.play(offlineRequest(target(), file)) }
                EpisodeLine(
                    if (video.id == last) Modifier.focusRequester(back) else Modifier, video, date, left = timeLeft(state, video.id), meta.background ?: meta.poster, wide,
                    arrow = arrowState(item.takeIf { file == null }, done = file != null, starting = offlineKey(meta.id, video.id) in picking),
                    canDownload = !state.fromDevice, arrowIcon = arrowIcon,
                    // Offline, a downloaded episode plays at once (its streams cannot be asked).
                    onClick = { if (file != null && (state.fromDevice || !online)) play() else streams.open(target()) },
                    onDownload = {
                        when (item?.state) {
                            null -> download()
                            DownloadState.FAILED -> app.retry(item.id)
                            DownloadState.PAUSED -> app.resume(item.id)
                            else -> onOpenDownloads()
                        }
                    },
                    menu = {
                        buildList {
                            if (file != null) add(MenuLine("Play download", Ph.Play) { play() })
                            if (!state.fromDevice) {
                                add(MenuLine("Streams", Ph.List) { streams.open(target()) })
                                if (file == null && item == null && !notOut) add(MenuLine("Download", Ph.Download) { download() })
                                markChoices(vm.state.value.meta?.videos.orEmpty(), video, Clock.System.now()).forEach { choice ->
                                    if (!notOut || video.watched || choice.videos.size > 1) add(MenuLine(choice.label, if (choice.watched) Ph.Eye else Ph.EyeOff) { vm.setWatched(choice.videos, choice.watched, app::say) })
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/** How much of the video in progress is left, in milliseconds. 0: it is another one, or it is not known. */
internal fun timeLeft(state: DetailState, videoId: String?): Long {
    val at = state.meta?.takeIf { it.resumeVideoId == videoId || !state.isSeries }?.resumePositionMs ?: 0
    return if (at > 0) (state.resumeDurationMs - at).coerceAtLeast(0) else 0
}

private val SeasonText = DeskText.Head.copy(fontWeight = FontWeight.Medium)

/** The seasons beside each other; when there are more than fit, in a menu. */
@Composable
private fun Seasons(vm: DetailViewModel, app: AppViewModel, seasons: List<Int>, chosen: Int?) = BoxWithConstraints {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val fits = remember(seasons, constraints.maxWidth, density) {
        val gap = with(density) { 26.dp.roundToPx() }
        var room = constraints.maxWidth + gap
        seasons.all { season ->
            room -= measurer.measure(seasonName(season), DeskText.Head, density = density).size.width + gap
            room >= 0
        }
    }
    if (!fits) return@BoxWithConstraints Select(seasonName(chosen ?: seasons.first()), Modifier.offset(x = (-12).dp), name = "Season", style = DeskText.Head) {
        seasons.map { season -> MenuLine(seasonName(season), chosen = season == chosen) { vm.selectSeason(season) } }
    }
    Row(Modifier.offset(x = (-8).dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        seasons.forEach { season ->
            val on = season == chosen
            Text(
                seasonName(season), style = if (on) DeskText.Head else SeasonText, color = if (on) Palette.Text else Palette.TextFaint, maxLines = 1, softWrap = false,
                modifier = Modifier.pressWithMenu({ seasonMarks(vm, app, season) }, 6.dp, role = Role.Tab) { vm.selectSeason(season) }.semantics { selected = on }.padding(horizontal = 8.dp, vertical = 7.dp),
            )
        }
    }
}

/** Marks a season as watched or not. */
internal fun seasonMarks(vm: DetailViewModel, app: AppViewModel, season: Int?): List<MenuLine> {
    val videos = vm.state.value.meta?.videos.orEmpty()
    val last = videos.lastOrNull { it.season == season } ?: return emptyList()
    // (Of a season with one episode the choice is that one.)
    return markChoices(videos, last, Clock.System.now()).let { all -> all.drop(1).ifEmpty { all } }.map { choice ->
        MenuLine(if (choice.label == UP_TO_HERE) "Mark all up to here as watched" else choice.label, if (choice.watched) Ph.Eye else Ph.EyeOff) { vm.setWatched(choice.videos, choice.watched, app::say) }
    }
}

private const val UP_TO_HERE = "Mark all up to here"

/** Downloads what is not here yet of the season that is shown. */
@Composable
private fun WholeSeason(app: AppViewModel, meta: MetaDetail, state: DetailState, queued: Map<String, DownloadItem>, files: Map<String, OfflineFile>, picking: Set<String>) {
    val out = state.episodes.filter { state.dates[it.id]?.notOut != true }
    if (out.isEmpty()) return
    val missing = out.filter { offlineKey(meta.id, it.id).let { key -> key !in files && key !in picking } && it.id !in queued }
    val here = out.all { offlineKey(meta.id, it.id) in files }
    Row(
        Modifier.offset(x = 8.dp).height(42.dp).press(8.dp, enabled = missing.isNotEmpty()) { app.smartDownloadAll(missing.map { targetOf(meta, it).snapshot }, meta.runtime) }.padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (missing.isEmpty()) Palette.TextDim else Palette.Text
        Icon(if (here) Ph.Check else Ph.Download, contentDescription = if (here) "Downloaded" else "Download", tint = color, modifier = Modifier.size(22.dp))
        Text(if (state.season == 0) "All specials" else if (state.season == null) "All episodes" else "Whole season", style = MenuText, color = color, maxLines = 1)
    }
}

/** [left]: what is left of it, in milliseconds, when it is in progress. */
@Composable
private fun EpisodeLine(
    modifier: Modifier, video: Video, date: EpisodeDate?, left: Long, showPicture: String?, wide: Boolean, arrow: ArrowState, canDownload: Boolean, arrowIcon: Painter,
    onClick: () -> Unit, onDownload: () -> Unit, menu: () -> List<MenuLine>,
) {
    val notOut = date?.notOut == true
    // Watched again: in progress, not over.
    val inProgress = video.progress > 0f
    val seen = video.watched && !inProgress
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    Row(
        modifier.fillMaxWidth().pressWithMenu(menu, 8.dp, source = source, onClick = onClick).padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (wide) 208.dp else 176.dp).height(if (wide) 117.dp else 99.dp).alpha(if (seen) 0.45f else 1f).clip(RoundedCornerShape(6.dp))) {
            EpisodeArtwork(video.thumbnail, showPicture, video.title, Modifier.fillMaxSize(), showTitle = false)
            if (inProgress) TimeLine({ video.progress }, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                episodeName(video.episode, video.title), style = if (seen) SeenName else EpisodeName, color = if (seen || notOut) Palette.TextDim else Palette.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when {
                arrow is ArrowState.Failed -> Text("Download failed", style = StateText, color = Palette.Rose)
                left > 0 -> Text(formatEta(left / 1000), style = StateText, color = Palette.Lamp, maxLines = 1)
                seen -> Text("Watched", style = StateText, color = Palette.TextFaint, maxLines = 1)
                date?.day != null -> Text(date.day, style = StateText, color = if (notOut) Palette.TextFaint else Palette.Text, maxLines = 1)
            }
            if (!video.overview.isNullOrBlank()) Text(
                video.overview.orEmpty(), style = EpisodeText, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp),
            )
        }
        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
            if (arrow is ArrowState.Done || (canDownload && (!notOut || arrow !is ArrowState.Idle))) DeskArrow(arrow, "Download ${video.title}", arrowIcon, over, onClick = onDownload)
        }
    }
}

private val EpisodeText = DeskText.Small.copy(lineHeight = 21.sp).whole()
private val EpisodeName = DeskText.Head.whole()
private val SeenName = EpisodeName.copy(fontWeight = FontWeight.Medium)
private val StateText = DeskText.Small.whole()
