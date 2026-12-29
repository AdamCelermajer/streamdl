package dev.streamdl.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.Credits
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Fade
import dev.streamdl.app.ui.desk.FilmArt
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideWidth
import dev.streamdl.app.ui.desk.SmallWait
import dev.streamdl.app.ui.desk.TopHeight
import dev.streamdl.app.ui.desk.onGround
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.Bar
import dev.streamdl.app.ui.streams.SavedRow
import dev.streamdl.app.ui.streams.StreamPanel
import dev.streamdl.app.ui.streams.StreamsViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// The page of a title on a computer: at the left its picture with what it is about, at the right the list of
// what can be played, which has nothing around it. (By touch: DetailScreen.kt.)

/** The page has the room it was drawn for. In a smaller window all of it is a little smaller. */
@Composable
internal fun wideTitle(): Boolean = windowDp().width > 1628

/** Less than this beside the side bar: the list is under what the title is about. */
private const val TWO = 640

@Composable
internal fun DeskTitle(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, kind: String, onOpenDownloads: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val meta = state.meta ?: state.hint.takeIf { state.loading }
    val series = state.isSeries || (state.meta == null && kind == "series")
    OnDeskKey(DeskKeys.refresh) { vm.load(quiet = true, fresh = true) }
    // (What is behind a page has no colour.)
    val page = Modifier.fillMaxSize().onGround()

    // A film's streams are asked for at once: under this kind of id they are found before its details are there.
    LaunchedEffect(state.meta, state.hint, state.channel, state.fromDevice) {
        val shown = vm.state.value
        val title = shown.meta ?: shown.hint?.takeIf { kind == "movie" && it.id.startsWith("tt") && Platform.current.isOnline() } ?: return@LaunchedEffect
        when {
            !shown.fromDevice && !shown.isSeries -> streams.show(if (shown.channel) channelTargetOf(title) else targetOf(title, null))
            // It is no film after all, or only what was saved of it is there.
            streams.state.value.target?.snapshot?.videoId == title.id && (shown.fromDevice || title.videos.none { it.id == title.id }) -> streams.close()
        }
    }
    // Something was watched: the list says until where, and with what.
    LaunchedEffect(state.meta?.resumePositionMs, state.meta?.resumeVideoId) { streams.lookAtLast() }

    if (meta == null) {
        if (!state.loading) MessageBox(Ph.Offline, "Could not open this title", page.padding(start = SideWidth), detail = state.error, actionLabel = "Try again", onAction = { vm.load() })
        return
    }
    // The episode whose streams are shown: the page is about it then.
    val videoId by remember(streams) { streams.state.map { it.target?.snapshot?.videoId }.distinctUntilChanged() }.collectAsStateWithLifecycle(streams.state.value.target?.snapshot?.videoId)
    val video = if (series && videoId != null) state.meta?.videos?.firstOrNull { it.id == videoId } else null
    LaunchedEffect(video?.id) { video?.season?.let { if (it != vm.state.value.season) vm.selectSeason(it) } }

    val window = windowDp()
    val wide = wideTitle()
    val room = window.width.dp - SideWidth
    if (room < TWO.dp) return Column(page.padding(start = SideWidth, top = TopHeight)) {
        About(app, vm, streams, meta, video, onOpenDownloads, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp))
        Playable(app, vm, streams, series, onOpenDownloads, Modifier.weight(1.3f).fillMaxWidth())
    }
    val list = minOf(if (wide) 780.dp else 590.dp, room * 0.52f)
    // (With what is around a line of the list it ends where every page does.)
    val end = PageSide - 16.dp
    val free = room - PageSide - list - end - 16.dp
    Box(page) {
        Art(vm, state, meta, video, Modifier.width(window.width.dp - list - end + 72.dp).fillMaxHeight())
        About(
            app, vm, streams, meta, video, onOpenDownloads,
            Modifier.align(Alignment.BottomStart).padding(start = SideWidth + PageSide, top = TopHeight, bottom = if (wide) 196.dp else 150.dp).width(free),
        )
        val credits = rememberCredits(meta, video, state.channel) { streams.close() }
        Credits(
            credits, Modifier.align(Alignment.BottomStart).padding(start = SideWidth + PageSide, bottom = if (wide) 46.dp else 30.dp).width(minOf(if (wide) 720.dp else 600.dp, free)), small = !wide,
        )
        Playable(app, vm, streams, series, onOpenDownloads, Modifier.align(Alignment.TopEnd).padding(top = 92.dp, end = end).width(list).fillMaxHeight())
    }
}

/** The picture of the title, or of the episode that is chosen. It is asked for at the size it is shown in. */
@Composable
private fun Art(vm: DetailViewModel, state: DetailState, meta: MetaDetail, video: Video?, modifier: Modifier) {
    var failed by remember(video?.thumbnail) { mutableStateOf(false) }
    val still = video?.thumbnail?.takeIf { it.isNotBlank() && !failed }
    // (A logo is no picture to fill a page with, and a poster only when it is known that there is nothing better.)
    val known = state.meta != null || !state.loading
    val own = (state.backdrop ?: meta.background)?.ifBlank { null } ?: meta.poster.takeIf { known && !state.channel && !Kinds.hasLogo(meta.kind) }
    val ground = LocalGround.current
    if (still == null && own == null && known) LaunchedEffect(ground) { ground.plain() }
    FilmArt(still ?: own, Fade.Title, BiasAlignment(-0.16f, -0.6f), modifier) { if (still != null) failed = true else vm.backdropFailed() }
}

/** What can be played: the streams of a film, or the episodes, in whose place come the streams of the one that is clicked. */
@Composable
private fun Playable(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, series: Boolean, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val videoId by remember(streams) { streams.state.map { it.target?.snapshot?.videoId }.distinctUntilChanged() }.collectAsStateWithLifecycle(streams.state.value.target?.snapshot?.videoId)
    val meta = state.meta
    // Where this video was left.
    val stoppedAt = if (meta != null && (!series || meta.resumeVideoId == videoId)) meta.resumePositionMs else 0
    val opened = rememberSaveable { mutableStateOf(emptyList<String>()) }
    if (!series) {
        if (videoId != null) StreamPanel(app, streams, stoppedAt, opened, onOpenDownloads, modifier)
        else if (state.fromDevice && meta != null) SavedFilm(app, meta, modifier) else Waits(modifier)
        return
    }
    if (meta == null) return Waits(modifier)
    var last by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(videoId) { videoId?.let { last = it } }
    // The one to go on with is in sight. (Kept here: the list is where it was when one comes back to it.)
    val list = remember(state.season) { LazyListState((state.episodes.indexOfFirst { it.id == (videoId ?: state.primaryVideoId) } - 1).coerceAtLeast(0)) }
    if (videoId == null) return DeskEpisodes(app, vm, streams, meta, list, last, onOpenDownloads, modifier)
    // Escape and the mouse's own button go back to the episodes first.
    LocalDesk.current?.OnBack { streams.close() }
    // (The row with the focus is gone.)
    val back = remember { FocusRequester() }
    val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(Unit) { if (byKeys) back.requestFocus() }
    StreamPanel(app, streams, stoppedAt, opened, onOpenDownloads, modifier, onEpisodes = { streams.close() }, back = Modifier.focusRequester(back))
}

@Composable
private fun Waits(modifier: Modifier) = Column(modifier) { Bar { SmallWait() } }

/** Offline: the film that is here. */
@Composable
private fun SavedFilm(app: AppViewModel, meta: MetaDetail, modifier: Modifier) {
    val target = remember(meta) { targetOf(meta, null) }
    val files by app.offlineFiles.collectAsStateWithLifecycle()
    val file = files[offlineKey(meta.id, target.snapshot.videoId)] ?: return
    Column(modifier) {
        Bar { Text("Downloaded", style = DeskText.Head) }
        SavedRow(file, meta.resumePositionMs) { PlayerLauncher.play(offlineRequest(target, file)) }
    }
}
