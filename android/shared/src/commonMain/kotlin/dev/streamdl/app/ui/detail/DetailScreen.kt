package dev.streamdl.app.ui.detail

import kotlin.concurrent.Volatile
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.List
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.CheckCircle
import dev.streamdl.app.ui.icons.CheckCircleOutline
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.DownloadDone
import dev.streamdl.app.ui.icons.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.player.AddonSubtitles
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.LoadingBox
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.Tag
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.RoundProgress
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.channelVideoId
import dev.streamdl.app.live.isChannelPage
import dev.streamdl.app.live.onNow
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.placeOf
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.DownloadArrow
import dev.streamdl.app.ui.streams.StreamsSheet
import dev.streamdl.app.ui.streams.StreamsTarget
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.episodes.nextToWatch
import dev.streamdl.app.ui.episodes.notOutYet
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import dev.streamdl.app.core.SyncMap

data class DetailState(
    val loading: Boolean = true,
    val meta: MetaDetail? = null,
    /**
     * Shown until [meta] is there: what the tapped poster said of the title (name, picture,
     * year, at best the description). Nothing of it can be played.
     */
    val hint: MetaDetail? = null,
    val error: String? = null,
    /** Seasons in display order; empty for movies and for series without season numbers. */
    val seasons: List<Int> = emptyList(),
    val season: Int? = null,
    val episodes: List<Video> = emptyList(),
    val inLibrary: Boolean = false,
    val libraryBusy: Boolean = false,
    /** A movie is watched: `MetaDetail.watched`, or what the user marked here since the details were loaded. */
    val movieWatched: Boolean = false,
    /** The video whose last played stream is still known: its Play button starts it without the streams sheet. */
    val directVideoId: String? = null,
    /**
     * The addons could not be asked (no connection) and the page shows what was saved with the
     * title's downloads: its downloaded videos only, played from the device. Loaded again from
     * the addons when the connection is back.
     */
    val fromDevice: Boolean = false,
    /** The length of the video in progress (the library's), for "49 min left" under Resume; 0 = unknown. */
    val resumeDurationMs: Long = 0,
    /** A live channel or a station ([isChannelPage]): one button that starts it, nothing of films and episodes. */
    val channel: Boolean = false,
) {
    val isSeries: Boolean get() = !channel && (episodes.isNotEmpty() || (meta != null && meta.defaultVideoId == null && meta.videos.isNotEmpty()))

    /** The episode the big button plays: the one in progress, else the one after the last watched, else the first of the shown season. */
    val primaryEpisode: Video? get() = if (!isSeries) null else meta?.videos?.firstOrNull { it.id == meta.resumeVideoId } ?: next ?: episodes.firstOrNull()

    /** Where the series goes on when nothing of it is in progress. */
    private val next: Video? by lazy(LazyThreadSafetyMode.NONE) { meta?.let { nextToWatch(it.videos, Clock.System.now()) } }

    /** The video id the big button plays. */
    val primaryVideoId: String? get() = if (isSeries) primaryEpisode?.id else meta?.let { if (channel) it.channelVideoId() else it.defaultVideoId ?: it.id }
}

class DetailViewModel : ViewModel() {
    private val _state = MutableStateFlow(DetailState())
    val state: StateFlow<DetailState> = _state
    private var kind = ""
    private var id = ""
    private var loadJob: Job? = null
    private var localJob: Job? = null

    /** Watched marks set here that the loaded details do not show yet: video id -> watched. */
    private val marks = SyncMap<String, Boolean>()

    @Volatile
    private var stale = false

    /** What the library knew of this title when its details were asked for: the video it stopped at, and whether it has a place there. */
    private var placeAtLoad: Pair<String?, Boolean>? = null

    @Volatile
    private var visible = false

    /** The season shown was chosen from details loaded earlier: the new ones may know better. */
    private var seasonIsGuess = false

    /** The screen is in front (not behind the player): changes are applied at once, else on return. */
    fun setVisible(visible: Boolean) {
        this.visible = visible
        if (!visible || _state.value.meta == null) return
        refreshLocal()
        if (stale) {
            // Something was played. Which episodes count as watched now, and whether a movie
            // does, is only in the details: asked for once per return from the player, quietly.
            // Everything else is local.
            load(quiet = true)
        }
    }

    /**
     * The details could not be loaded and the connection is back: asks again. False when there
     * is nothing to ask again for (they are there, or a load is running).
     */
    fun retryFailed(): Boolean {
        val s = _state.value
        if (s.loading || id.isEmpty()) return false
        return when {
            s.meta == null && s.error != null -> {
                load(quiet = false)
                true
            }
            // The saved copy of a download is shown: the full details replace it quietly.
            s.meta != null && s.fromDevice -> {
                load(quiet = true)
                true
            }
            else -> false
        }
    }

    init {
        viewModelScope.launch {
            val core = runCatching { CoreProvider.await() }.getOrNull() ?: return@launch
            core.events.collect { event ->
                // Library state changed (the Library button, a watched mark, a sync, the player's
                // reports). The details themselves did not: they are not fetched again, the
                // library's part of them is read from memory and laid over the copy that is here.
                if (event is CoreEvent.LibraryChanged) {
                    if (visible) refreshLocal() else stale = true
                }
            }
        }
    }

    fun start(kind: String, id: String) {
        if (this.kind == kind && this.id == id) return
        this.kind = kind
        this.id = id
        // Its new episodes were seen: no mark on its poster any more.
        viewModelScope.launch(ioDispatcher) { runCatching { CoreProvider.await().seenNewEpisodes(id) } }
        // Offline the page is the saved copy of a download ([savedDetail]), which says so.
        val known = if (Platform.current.isOnline()) TitleCache.details(kind, id) else null
        if (known == null) {
            _state.update { it.copy(hint = TitleCache.hint(kind, id)) }
            load(quiet = false)
        } else {
            // Opened a while ago: shown as it was then, and brought up to date behind it.
            seasonIsGuess = true
            viewModelScope.launch {
                show(known, fromDevice = false)
                refreshLocal()
            }
            load(quiet = true)
        }
    }

    fun load(quiet: Boolean = false) {
        loadJob?.cancel()
        stale = false
        loadJob = viewModelScope.launch {
            if (!quiet) _state.update { it.copy(loading = true, error = null) }
            try {
                val marksBefore = marks.snapshot()
                val core = CoreProvider.await()
                placeAtLoad = stopOf(withContext(ioDispatcher) { core.titleState(id) }.item)
                val meta = core.meta(kind, id)
                // The details are the authority again: on the episodes (`Video.watched`) and on a
                // movie (`MetaDetail.watched`, from its library item, also a hidden one). That
                // flag is not used for a series: it stays set once anything of it was watched.
                // A mark set while they were on their way is newer than they are and stays.
                marksBefore.forEach { (videoId, watched) -> marks.remove(videoId, watched) }
                TitleCache.loaded(kind, id, meta)
                val newSeason = seasonIsGuess
                seasonIsGuess = false
                show(meta, fromDevice = false, newSeason)
                refreshLocal()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // No answer from the addons (offline): a downloaded title is shown from what was
                // saved with its downloads, with its Play button, instead of a dead end.
                val saved = if (_state.value.meta == null || _state.value.fromDevice) savedDetail() else null
                if (saved != null) {
                    show(saved, fromDevice = true)
                    refreshLocal()
                } else if (!quiet) {
                    _state.update { it.copy(loading = false, error = explained(t.userMessage())) }
                }
            }
        }
    }

    /** [problem], and that Android keeps the app from an addon in the home network, if there is one. */
    private suspend fun explained(problem: String): String = try {
        val closed = withContext(ioDispatcher) { CoreProvider.await().addons() }.firstOrNull { HomeNetwork.closed(it.transportUrl) }
        if (closed != null) HomeNetwork.explained(problem, closed.transportUrl) else problem
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        problem
    }

    /** [newSeason]: the season to show is chosen anew; otherwise the one shown stays. */
    private suspend fun show(meta: MetaDetail, fromDevice: Boolean, newSeason: Boolean = false) {
        val movieId = (meta.defaultVideoId ?: meta.id).takeIf { meta.videos.size <= 1 }
        val channel = isChannel(meta)
        _state.update { old ->
            val seasons = if (channel) emptyList() else meta.videos.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))
            val resumeSeason = meta.videos.firstOrNull { it.id == meta.resumeVideoId }?.season
            val nextSeason = if (resumeSeason == null) nextToWatch(meta.videos, Clock.System.now())?.season else null
            val season = old.season?.takeIf { it in seasons && !newSeason } ?: (resumeSeason ?: nextSeason)?.takeIf { it in seasons } ?: seasons.firstOrNull()
            old.copy(
                loading = false, meta = meta, error = null, seasons = seasons, season = season,
                episodes = episodesOf(meta, seasons, season, channel), inLibrary = meta.inLibrary, channel = channel,
                movieWatched = movieId != null && (marks[movieId] ?: meta.watched),
                fromDevice = fromDevice,
            )
        }
        checkDirect()
    }

    /** Asked again on the return from the player: that is where a station of type "movie" shows that it is one. */
    private fun isChannel(meta: MetaDetail) = meta.isChannelPage(LiveTitles.shared.isLive(meta.id), Clock.System.now())

    /** What was saved with this title's downloads (no network), or null when nothing of it is downloaded. */
    private suspend fun savedDetail(): MetaDetail? = try {
        val library = withContext(ioDispatcher) { CoreProvider.await().offlineLibrary() }
        savedDetailOf(library, id)
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        null
    }

    /**
     * Lays the library's current state (in library, what is in progress and how far, the watched
     * marks set here) over the details that are already loaded. No network.
     */
    private fun refreshLocal() {
        localJob?.cancel()
        localJob = viewModelScope.launch {
            val metaId = _state.value.meta?.id ?: return@launch
            try {
                val core = CoreProvider.await()
                val (inLibrary, item) = withContext(ioDispatcher) { core.titleState(metaId) }
                _state.update { s ->
                    val meta = s.meta?.takeIf { it.id == metaId } ?: return@update s
                    val inProgress = item?.videoId?.takeIf { item.positionMs > 0 }
                    val videos = meta.videos.map { v ->
                        val progress = if (item != null && item.videoId == v.id && item.durationMs > 0) item.progress else 0f
                        val watched = marks[v.id] ?: v.watched
                        if (v.progress != progress || v.watched != watched) v.copy(progress = progress, watched = watched) else v
                    }
                    val updated = meta.copy(
                        videos = videos, inLibrary = inLibrary,
                        resumeVideoId = inProgress, resumePositionMs = if (inProgress != null) item.positionMs else 0,
                    )
                    val channel = isChannel(updated)
                    s.copy(
                        channel = channel,
                        meta = updated, episodes = episodesOf(updated, s.seasons, s.season, channel), inLibrary = if (s.libraryBusy) s.inLibrary else inLibrary,
                        resumeDurationMs = if (inProgress != null) item.durationMs else 0,
                    )
                }
                checkDirect()
                // It went on to another video, or was over, after the details were asked for (the
                // player reports its end when this page is in front already; an episode one
                // listens to ends while the page is open): their watched marks are older than that.
                val before = placeAtLoad
                if (visible && !_state.value.fromDevice && before != null && stopOf(item) != before) load(quiet = true)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    private fun stopOf(item: LibraryItem?): Pair<String?, Boolean> = item?.videoId to ((item?.positionMs ?: 0) > 0)

    /** Is the last played stream of the big button's video still known (memory or a local file, no network)? */
    private suspend fun checkDirect() {
        val s = _state.value
        val metaId = s.meta?.id ?: return
        val videoId = s.primaryVideoId
        val known = videoId != null && try {
            withContext(ioDispatcher) { CoreProvider.await().lastStream(metaId, videoId)?.playable == true }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            false
        }
        _state.update { if (it.meta?.id == metaId) it.copy(directVideoId = videoId.takeIf { known }) else it }
        // One tap starts this video: the player finds its subtitles ready.
        if (known) AddonSubtitles.prefetch(kind, videoId)
    }

    private fun episodesOf(meta: MetaDetail, seasons: List<Int>, season: Int?, channel: Boolean = _state.value.channel): List<Video> {
        if (channel || (meta.videos.size <= 1 && meta.defaultVideoId != null)) return emptyList()
        val list = if (seasons.isEmpty()) meta.videos else meta.videos.filter { it.season == season }
        return list.distinctBy { it.id }
    }

    fun selectSeason(season: Int) {
        seasonIsGuess = false
        _state.update { s -> s.meta?.let { s.copy(season = season, episodes = episodesOf(it, s.seasons, season)) } ?: s }
        viewModelScope.launch { checkDirect() }
    }

    fun toggleLibrary(onError: (String) -> Unit) {
        val meta = _state.value.meta ?: return
        val add = !_state.value.inLibrary
        viewModelScope.launch {
            _state.update { it.copy(libraryBusy = true) }
            try {
                val core = CoreProvider.await()
                if (add) core.addToLibrary(meta.kind, meta.id) else core.removeFromLibrary(meta.id)
                _state.update { it.copy(inLibrary = add, libraryBusy = false) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(libraryBusy = false) }
                onError(t.userMessage())
            }
        }
    }

    /** Marks an episode ([video]) or the movie (null) as watched or not. Shown at once, undone if it fails. */
    fun setWatched(video: Video?, watched: Boolean, onError: (String) -> Unit) {
        val meta = _state.value.meta ?: return
        val videoId = video?.id ?: meta.defaultVideoId ?: meta.id
        val before = marks.put(videoId, watched)
        showMarks(meta.id, mapOf(videoId to watched), movie = video == null)
        viewModelScope.launch {
            try {
                CoreProvider.await().markWatched(meta.id, videoId, watched)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (before == null) marks.remove(videoId) else marks[videoId] = before
                showMarks(meta.id, mapOf(videoId to (before ?: !watched)), movie = video == null)
                onError(t.userMessage())
            }
        }
    }

    /** Marks several episodes at once (`WatchedCheck`): a season, all up to one. Shown at once, undone if it fails. */
    fun setWatched(videos: List<Video>, watched: Boolean, onError: (String) -> Unit) {
        val meta = _state.value.meta ?: return
        videos.singleOrNull()?.let { return setWatched(it, watched, onError) }
        val before = videos.associate { it.id to marks.put(it.id, watched) }
        showMarks(meta.id, videos.associate { it.id to watched }, movie = false)
        viewModelScope.launch {
            try {
                CoreProvider.await().markVideosWatched(meta.id, videos.map { it.id }, watched)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                before.forEach { (id, mark) -> if (mark == null) marks.remove(id) else marks[id] = mark }
                showMarks(meta.id, before.mapValues { it.value ?: !watched }, movie = false)
                onError(t.userMessage())
            }
        }
    }

    /** [watched]: video id -> watched. A movie has one. */
    private fun showMarks(metaId: String, watched: Map<String, Boolean>, movie: Boolean) {
        _state.update { s ->
            val meta = s.meta?.takeIf { it.id == metaId } ?: return@update s
            var updated = meta.copy(videos = meta.videos.map { v -> watched[v.id]?.takeIf { it != v.watched }?.let { v.copy(watched = it) } ?: v })
            val movieWatched = watched.values.firstOrNull().takeIf { movie }
            // A movie marked watched has nothing left to resume (the core clears its position).
            if (movieWatched == true) updated = updated.copy(resumeVideoId = null, resumePositionMs = 0)
            // The page opens with it the next time, too.
            if (!s.fromDevice) TitleCache.loaded(kind, id, updated)
            s.copy(meta = updated, episodes = episodesOf(updated, s.seasons, s.season), movieWatched = movieWatched ?: s.movieWatched)
        }
    }
}

private fun snapshotOf(meta: MetaDetail, video: Video?): MetaSnapshot = MetaSnapshot(
    metaId = meta.id, kind = meta.kind, name = meta.name, year = meta.year,
    poster = meta.poster, background = meta.background, description = meta.description,
    videoId = video?.id ?: meta.defaultVideoId ?: meta.id,
    season = video?.season, episode = video?.episode,
    episodeTitle = video?.title, episodeOverview = video?.overview, episodeThumbnail = video?.thumbnail,
)

private fun targetOf(meta: MetaDetail, video: Video?): StreamsTarget {
    val code = episodeCode(video?.season, video?.episode)
    val subtitle = when {
        video == null -> meta.releaseInfo ?: meta.year?.toString()
        code != null -> "$code - ${video.title}"
        else -> video.title
    }
    return StreamsTarget(title = meta.name, subtitle = subtitle, snapshot = snapshotOf(meta, video), released = video?.released, notOut = video?.notOutYet(meta.videos, Clock.System.now()) ?: false)
}

/** A channel or a station: its page has one video, whatever the addon lists. */
private fun channelTargetOf(meta: MetaDetail): StreamsTarget =
    StreamsTarget(title = meta.name, subtitle = null, snapshot = snapshotOf(meta, null).copy(videoId = meta.channelVideoId()), channel = true)

/** The downloaded file of [target]'s video, for the player. */
private fun offlineRequest(target: StreamsTarget, file: OfflineFile): PlayRequest {
    val m = target.snapshot
    return PlayRequest(
        url = file.filePath, title = target.title, subtitle = target.subtitle,
        kind = m.kind, metaId = m.metaId, videoId = m.videoId,
        poster = m.poster, season = m.season, episode = m.episode,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    app: AppViewModel,
    kind: String,
    id: String,
    onBack: () -> Unit,
    /** The streams sheet's "View" on a download in progress. */
    onOpenDownloads: () -> Unit = {},
    /** The player asks for the streams of another title: its page is to be opened. */
    onOtherTitle: (kind: String, id: String) -> Unit = { _, _ -> },
    // Started here, not by an effect: the first frame already shows what is known of the title.
    vm: DetailViewModel = viewModel { DetailViewModel().apply { start(kind, id) } },
    streams: StreamsViewModel = viewModel { StreamsViewModel() },
) {
    LaunchedEffect(kind, id) { vm.start(kind, id) }
    LifecycleResumeEffect(vm) {
        vm.setVisible(true)
        onPauseOrDispose { vm.setVisible(false) }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val streamsState by streams.state.collectAsStateWithLifecycle()
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val picking by app.picking.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    // The details could not be loaded (no connection): when the connection is back they are
    // asked for again, without a tap on "Try again". The core hears of the connection on a path
    // of its own and a new network needs a moment, so: a short wait, and one more try if the
    // first one was too early. Not more: an error that stays is shown with its button.
    val online by app.online.collectAsStateWithLifecycle()
    LaunchedEffect(online, vm) {
        if (!online) return@LaunchedEffect
        for (wait in longArrayOf(500, 3_000)) {
            delay(wait)
            if (!vm.retryFailed()) break
            vm.state.first { !it.loading }
        }
    }

    // The player opens only while this screen is in front: a stream that becomes ready later
    // (an addon that is slow to answer) must not start an activity from the background or pop up
    // when the user comes back. Leaving the screen stops the wait, and it stops it at once (on
    // pause, where taking requests ends too): a link that became ready between pause and stop
    // would otherwise wait for the return and open the player then.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(streams, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            streams.playRequests.collect { PlayerLauncher.play(it) }
        }
    }
    LifecycleResumeEffect(streams) {
        onPauseOrDispose { streams.cancelPlay() }
    }

    // Until the details are there, the page shows what the tapped poster said ([ready] is false).
    val ready = state.meta != null
    val meta = state.meta ?: state.hint.takeIf { state.loading }
    // (Of the downloads only this title's: the list changes twice a second while one runs.)
    val downloads by rememberDownloads(app, meta?.id) { it.metaId == meta?.id }

    // The player was closed with "Other streams" on its error screen: the sheet opens for that
    // video, if this is its title's page. Else (a radio's, or the small window's, while this title
    // is looked at) its own page opens over this one and takes the request.
    val otherStreams by PlayerLauncher.otherStreamsRequest.collectAsStateWithLifecycle()
    val noDetails = state.meta == null && !state.loading
    LaunchedEffect(otherStreams, state.meta?.id, noDetails) {
        val wanted = otherStreams ?: return@LaunchedEffect
        val shown = vm.state.value.meta
        if (wanted.metaId != id && wanted.metaId != shown?.id) {
            if (shown != null || noDetails) onOtherTitle(wanted.kind, wanted.metaId)
            return@LaunchedEffect
        }
        if (shown == null) return@LaunchedEffect
        if (vm.state.value.channel) {
            streams.open(channelTargetOf(shown))
        } else {
            val series = vm.state.value.isSeries
            val video = shown.videos.firstOrNull { it.id == wanted.videoId }
            if (!series || video != null) streams.open(targetOf(shown, video.takeIf { series }))
        }
        PlayerLauncher.otherStreamsShown()
    }
    // Left before its details came: the wish is over, and does not open this page again later.
    DisposableEffect(id) {
        onDispose { if (PlayerLauncher.otherStreamsRequest.value?.metaId == id) PlayerLauncher.otherStreamsShown() }
    }
    // A stremio:// link to one video of this title: its list of streams opens.
    val linked by AppLinks.video.collectAsStateWithLifecycle()
    LaunchedEffect(linked, state.meta?.id) {
        val wanted = linked?.takeIf { it.metaId == id } ?: return@LaunchedEffect
        val shown = vm.state.value.meta ?: return@LaunchedEffect
        val series = vm.state.value.isSeries
        val video = shown.videos.firstOrNull { it.id == wanted.videoId }
        video?.season?.let(vm::selectSeason)
        if (vm.state.value.channel) { if (wanted.streams) streams.open(channelTargetOf(shown)) }
        else if (wanted.streams && (!series || video != null)) streams.open(targetOf(shown, video.takeIf { series }))
        AppLinks.video.value = null
    }

    when {
        meta == null && state.loading -> Column(Modifier.fillMaxSize()) {
            ScreenHeader("", onBack = onBack)
            LoadingBox()
        }
        meta == null -> Column(Modifier.fillMaxSize()) {
            ScreenHeader("", onBack = onBack)
            MessageBox(Icons.Rounded.CloudOff, "Could not open this title", detail = state.error, actionLabel = "Try again", onAction = { vm.load() })
        }
        else -> {
            val queueByVideo = remember(downloads, meta.id) { downloads.associateBy { it.videoId } }
            val isSeries = state.isSeries
            // What the big button plays: the movie, or the episode in progress (else the first one).
            val primaryEpisode = state.primaryEpisode
            val primaryId = state.primaryVideoId
            val primaryOffline = primaryId?.let { offlineFiles[offlineKey(meta.id, it)] }
            val primaryQueued = primaryId?.let(queueByVideo::get)
            val canPlay = ready && (!isSeries || primaryEpisode != null)
            val starting = primaryId != null && streamsState.directVideoId == primaryId
            // A download plays from the device, and a video played before starts with the stream
            // it was played with. The streams sheet is then one tap further ("Other streams").
            val direct = primaryOffline != null || (primaryId != null && state.directVideoId == primaryId)
            val playPrimary = if (state.channel) ({ streams.startChannel(channelTargetOf(meta)) }) else ({
                val target = targetOf(meta, primaryEpisode)
                if (primaryOffline != null) PlayerLauncher.play(offlineRequest(target, primaryOffline)) else streams.resume(target)
            })
            // The download button: the app picks the stream (Settings > Smart download). If none
            // fits, the streams sheet opens for the user to pick one, unless the page was left.
            val download = { video: Video? ->
                val target = targetOf(meta, video)
                app.smartDownload(target.snapshot, meta.runtime) { reason ->
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && streams.state.value.target == null) {
                        streams.open(target, notice = reason)
                    } else {
                        app.say("${episodeCode(video?.season, video?.episode) ?: target.title} was not downloaded. ${reason ?: "No streams were found."}")
                    }
                }
            }
            // The page is the saved copy of a download (offline): only what plays from the
            // device is offered; the library, watched marks and other streams need the addons.
            val fromDevice = state.fromDevice
            // How far the video Resume continues is, and what is left of it.
            val resumeMs = if (isSeries) meta.resumePositionMs.takeIf { primaryEpisode?.id == meta.resumeVideoId } ?: 0 else meta.resumePositionMs
            val resumeLeft = if (resumeMs > 0 && state.resumeDurationMs > resumeMs) state.resumeDurationMs - resumeMs else 0
            // A channel that has its programme in the list of videos.
            val onNow = remember(meta, state.channel) { if (state.channel) meta.onNow(Clock.System.now()) else null }
            val list = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 32.dp)) {
                item(key = "hero", contentType = "hero") {
                    Hero(meta, onBack, state.channel)
                }
                if (fromDevice) {
                    item(key = "saved", contentType = "saved") {
                        Row(
                            Modifier.padding(horizontal = 20.dp, vertical = 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .background(Palette.Slate).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(18.dp))
                            // (Online: its addon does not answer, or no longer knows the title.)
                            val why = if (online) "Could not load the details." else "You are offline."
                            Text(
                                why,
                                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                            )
                        }
                    }
                }
                item(key = "actions", contentType = "actions") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // As high as the buttons that take its place.
                    if (!ready) Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    } else FlowRow(
                        Modifier.fillMaxWidth(), maxItemsInEachRow = if (bigButtonsFit()) 2 else 1,
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (canPlay) {
                            Button(onClick = playPrimary, modifier = Modifier.weight(1f), contentPadding = BIG_BUTTON_PADDING) {
                                if (starting) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, color = LocalContentColor.current, modifier = Modifier.size(18.dp))
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                val label = if (!isSeries) {
                                    val start = if (Kinds.isSoundOnly(meta.kind) || LiveTitles.shared.of(meta.id)?.sound == true) "Listen" else "Watch"
                                    when {
                                        state.channel -> start
                                        meta.resumePositionMs > 0 -> "Resume"
                                        fromDevice || (!online && primaryOffline != null) -> "Play download"
                                        else -> start
                                    }
                                } else {
                                    val verb = if (primaryEpisode != null && primaryEpisode.id == meta.resumeVideoId) "Resume" else "Play"
                                    listOfNotNull(verb, episodeCode(primaryEpisode?.season, primaryEpisode?.episode)).joinToString(" ")
                                }
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (!fromDevice) {
                            OutlinedButton(onClick = { vm.toggleLibrary(app::say) }, enabled = !state.libraryBusy, modifier = Modifier.weight(1f), contentPadding = BIG_BUTTON_PADDING) {
                                Icon(if (state.inLibrary) Icons.Rounded.Check else Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (state.inLibrary) "In library" else "Library", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (canPlay && resumeLeft > 0 && !state.channel) {
                        // Where Resume picks up: how far, and how much is left.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            RoundProgress(resumeMs.toFloat() / state.resumeDurationMs, Modifier.weight(1f), color = Palette.Amber, height = 4.dp)
                            Text(formatEta(resumeLeft / 1000), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, maxLines = 1)
                        }
                    }
                    }
                }
                val showState = !isSeries && (primaryOffline != null || primaryQueued != null)
                val trailer = meta.trailerUrl?.takeIf { ready && !fromDevice && !state.channel }
                if ((canPlay && !state.channel && (direct || showState || !isSeries) && !(fromDevice && !showState)) || trailer != null) {
                    item(key = "more", contentType = "more") {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            // A movie has no episode row to carry its download state.
                            if (showState) DownloadTag(primaryQueued, primaryOffline, Modifier.padding(horizontal = 8.dp))
                            if (!isSeries && !showState && !fromDevice && primaryId != null) {
                                val finding = offlineKey(meta.id, primaryId) in picking
                                TextButton(onClick = { download(null) }, enabled = !finding) {
                                    if (finding) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                    else Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (finding) "Finding a stream" else "Download")
                                }
                            }
                            if (direct && !fromDevice) {
                                TextButton(onClick = { streams.open(targetOf(meta, primaryEpisode)) }) {
                                    Icon(Icons.AutoMirrored.Rounded.List, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Other streams")
                                }
                            }
                            if (!isSeries && !fromDevice) {
                                // Played again part of the way (Resume): in progress, not watched.
                                // "Mark watched" settles it (and ends the Resume).
                                val watched = state.movieWatched && meta.resumePositionMs <= 0
                                TextButton(onClick = { vm.setWatched(null, !watched, app::say) }) {
                                    Icon(
                                        if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline, contentDescription = null,
                                        tint = if (watched) Palette.Amber else LocalContentColor.current, modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (watched) "Watched" else "Mark watched", color = if (watched) Palette.Amber else Color.Unspecified)
                                }
                            }
                            if (trailer != null) {
                                TextButton(onClick = { if (!uriHandler.openOutside(trailer)) app.say("No app can open the trailer") }) {
                                    Icon(Icons.Rounded.Movie, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Trailer", Modifier.semantics { contentDescription = "Trailer. Opens ${placeOf(trailer)}" })
                                }
                            }
                        }
                    }
                }
                if (onNow != null) {
                    item(key = "now", contentType = "now") {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("On now: ${onNow.title}", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            onNow.next?.let { Text("Next: $it", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                item(key = "about", contentType = "about") {
                    About(meta)
                }
                if (state.seasons.size > 1 || (state.seasons.size == 1 && state.episodes.isNotEmpty())) {
                    item(key = "seasons", contentType = "seasons") {
                        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                            items(state.seasons, key = { it }) { season ->
                                FilterChip(
                                    selected = season == state.season,
                                    onClick = { vm.selectSeason(season) },
                                    label = { Text(if (season == 0) "Specials" else "Season $season") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Palette.Amber, selectedLabelColor = Palette.Ink,
                                    ),
                                )
                            }
                        }
                    }
                }
                items(state.episodes, key = { it.id }, contentType = { "episode" }) { video ->
                    val file = offlineFiles[offlineKey(meta.id, video.id)]
                    EpisodeRow(
                        video = video,
                        showPicture = meta.background ?: meta.poster,
                        queued = queueByVideo[video.id],
                        offline = file,
                        // Offline, a downloaded episode plays at once (its streams cannot be asked).
                        onClick = {
                            if (file != null && (fromDevice || !online)) PlayerLauncher.play(offlineRequest(targetOf(meta, video), file))
                            else streams.open(targetOf(meta, video))
                        },
                        watchedCheck = if (fromDevice) null else ({ WatchedCheck(video, { vm.state.value.meta?.videos.orEmpty() }, { videos, watched -> vm.setWatched(videos, watched, app::say) }) }),
                        picking = offlineKey(meta.id, video.id) in picking,
                        onDownload = if (fromDevice) null else ({
                            val item = queueByVideo[video.id]
                            if (item == null) download(video) else when (item.state) {
                                DownloadState.FAILED -> app.retry(item.id)
                                DownloadState.PAUSED -> app.resume(item.id)
                                else -> Unit
                            }
                        }),
                    )
                }
            }
            // The page does not run into the clock when it is scrolled.
            Box(
                Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).drawBehind {
                    val scrolled = if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / 96.dp.toPx()).coerceAtMost(1f)
                    drawRect(Palette.Ink, alpha = 0.9f * scrolled)
                },
            )
        }
    }

    StreamsSheet(app, streams, onOpenDownloads = {
        streams.close()
        onOpenDownloads()
    })
}

/** Less than usual at the sides: "Resume S01E02" stays whole also on a phone 360 dp wide. */
private val BIG_BUTTON_PADDING = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/** "Resume S01E02" and the icon have room in half of the page; else the buttons stand one below the other. (Measured: a font does not grow evenly.) */
@Composable
private fun bigButtonsFit(): Boolean {
    val text = rememberTextMeasurer().measure("Resume S01E02", MaterialTheme.typography.labelLarge, maxLines = 1).size.width
    return (windowDp().width - 50) / 2 - 50 >= with(LocalDensity.current) { text.toDp().value }
}

@Composable
private fun Hero(meta: MetaDetail, onBack: () -> Unit, channel: Boolean) {
    // At most 280 dp, and less than half of a low window (a phone on its side), so the
    // description and the buttons are not pushed off the screen.
    val window = windowDp()
    val low = window.height < 480
    val height = (window.height * 0.45f).dp.coerceIn(170.dp, 280.dp)
    Box(Modifier.fillMaxWidth().height(height)) {
        WidePicture(meta.kind, meta.background, meta.poster ?: meta.logo, meta.name, Modifier.fillMaxSize(), logo = channel || Kinds.hasLogo(meta.kind))
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color(0x66090B10), 0.35f to Color.Transparent, 1f to Palette.Ink),
            ),
        )
        // The status bar's white clock and icons stay readable over a bright backdrop.
        Box(
            Modifier.fillMaxWidth().height(96.dp).background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))),
        )
        Box(
            Modifier.statusBarsPadding().padding(8.dp).size(40.dp).clip(CircleShape).background(Color(0x80090B10)).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
        }
        TitleMenu(meta, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp))
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(meta.name, style = MaterialTheme.typography.headlineMedium, maxLines = if (low) 2 else 3, overflow = TextOverflow.Ellipsis)
            val facts = if (channel) "" else listOfNotNull(
                meta.releaseInfo ?: meta.year?.toString(),
                meta.runtime,
                meta.imdbRating?.takeIf { it.isNotBlank() }?.let { "IMDb $it" },
            ).joinToString("  ·  ")
            if (facts.isNotBlank()) Text(facts, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        }
    }
}

@Composable
private fun About(meta: MetaDetail) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (meta.genres.isNotEmpty()) {
            Names(meta.genres.take(4), meta.linksOf("genres"), MaterialTheme.typography.labelSmall, Palette.Amber, separator = "  /  ", linkColor = Palette.Amber)
        }
        val description = meta.description
        if (!description.isNullOrBlank()) {
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { expanded = !expanded },
            )
        }
        if (meta.cast.isNotEmpty()) {
            Names(meta.cast.take(5), meta.linksOf("cast"), MaterialTheme.typography.bodySmall, Palette.TextFaint, label = "Cast: ")
        }
        if (meta.directors.isNotEmpty()) {
            Names(meta.directors.take(3), meta.linksOf("directors", "director"), MaterialTheme.typography.bodySmall, Palette.TextFaint, label = "Director: ")
        }
        val similar = meta.linksOf("similar")
        Names(similar.keys.take(6), similar, MaterialTheme.typography.bodySmall, Palette.TextFaint, label = "Similar: ")
    }
}

/** The download state of one video as a small tag: a finished file, else its place in the queue. */
@Composable
private fun DownloadTag(queued: DownloadItem?, offline: OfflineFile?, modifier: Modifier = Modifier) {
    when {
        offline != null -> Tag("Downloaded", Palette.Mint, modifier, icon = Icons.Rounded.DownloadDone)
        queued != null -> when (queued.state) {
            DownloadState.DOWNLOADING -> Tag("Downloading ${(queued.progress * 100).toInt()}%", Palette.Cyan, modifier)
            DownloadState.PAUSED -> Tag("Paused ${(queued.progress * 100).toInt()}%", Palette.TextDim, modifier)
            DownloadState.FAILED -> Tag("Download failed", Palette.Rose, modifier)
            DownloadState.COMPLETED -> Tag("Downloaded", Palette.Mint, modifier, icon = Icons.Rounded.DownloadDone)
            else -> Tag("Queued", Palette.Cyan, modifier)
        }
    }
}

/**
 * An episode: tap opens the streams. At the end the arrow downloads it (the app picks the
 * stream) and shows how far that is, and the check marks the episode watched or not. The tag
 * under the text says the download's state in words; it is not a button.
 */
@Composable
private fun EpisodeRow(
    video: Video,
    /** For an episode without a picture of its own. */
    showPicture: String?,
    queued: DownloadItem?,
    offline: OfflineFile?,
    onClick: () -> Unit,
    watchedCheck: (@Composable () -> Unit)?,
    picking: Boolean,
    onDownload: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small)) {
            val number = video.episode?.toString().orEmpty()
            EpisodeArtwork(video.thumbnail, showPicture, number, Modifier.fillMaxSize(), number = number)
            if (video.progress > 0f && !video.watched) ThinProgress(video.progress, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                listOfNotNull(video.episode?.let { "$it." }, video.title).joinToString(" "),
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val released = video.released?.take(10)
            if (!released.isNullOrBlank()) Text(released, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            val overview = video.overview
            if (!overview.isNullOrBlank()) {
                Text(overview, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            DownloadTag(queued, offline)
        }
        // One above the other: beside each other they would leave the text no room on a phone.
        if (onDownload != null || watchedCheck != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (onDownload != null) {
                DownloadArrow(
                    arrowState(queued, done = offline != null, starting = picking),
                    spoken = listOfNotNull(episodeCode(video.season, video.episode), video.title).joinToString(" "),
                    enabled = true, onClick = onDownload, icon = Icons.Rounded.Download, outlined = false,
                )
            }
            watchedCheck?.invoke()
        }
    }
}
