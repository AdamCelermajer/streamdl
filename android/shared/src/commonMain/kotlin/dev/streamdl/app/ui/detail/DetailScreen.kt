package dev.streamdl.app.ui.detail

import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.downloads.downloadActions
import dev.streamdl.app.ui.common.picturesAhead
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.OnDeskKey
import dev.streamdl.app.ui.desk.DeskKeys
import dev.streamdl.app.ui.desk.scrolls
import dev.streamdl.app.ui.desk.rightClick
import dev.streamdl.app.ui.desk.rowWidth
import androidx.compose.foundation.lazy.LazyListScope
import dev.streamdl.app.ui.episodes.EpisodeDate
import dev.streamdl.app.ui.episodes.episodeDates
import dev.streamdl.app.ui.desk.LocalDesk
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.SyncMap
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.OnNow
import dev.streamdl.app.live.channelVideoId
import dev.streamdl.app.live.isChannelPage
import dev.streamdl.app.live.isLive
import dev.streamdl.app.live.onNow
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.AddonSubtitles
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.amberChip
import dev.streamdl.app.player.releasedAt
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.addons.AppLinks
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.ButtonSide
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.Foldable
import dev.streamdl.app.ui.common.IconButton
import dev.streamdl.app.ui.common.MessageBox
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.PageTop
import dev.streamdl.app.ui.common.RoundProgress
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.ScreenHeader
import dev.streamdl.app.ui.common.SidePicture
import dev.streamdl.app.ui.common.ThinProgress
import dev.streamdl.app.ui.common.WidePicture
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.placeOf
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.common.wholeInView
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.episodes.DeviceOffset
import dev.streamdl.app.ui.episodes.nextToWatch
import dev.streamdl.app.ui.episodes.notOutYet
import dev.streamdl.app.ui.episodes.releaseDay
import dev.streamdl.app.ui.icons.Add
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Check
import dev.streamdl.app.ui.icons.CheckCircle
import dev.streamdl.app.ui.icons.CheckCircleOutline
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.List
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.DownloadArrow
import dev.streamdl.app.ui.streams.StreamsSheet
import dev.streamdl.app.ui.streams.StreamsTarget
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.EpisodeState
import dev.streamdl.app.ui.tv.Front
import dev.streamdl.app.ui.tv.Plan
import dev.streamdl.app.ui.tv.PlayState
import dev.streamdl.app.ui.tv.Show
import dev.streamdl.app.ui.tv.TvTitle
import dev.streamdl.app.ui.tv.episodeWords
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetailState(
    val loading: Boolean = true,
    val meta: MetaDetail? = null,
    /**
     * Shown until [meta] is there: what the tapped poster said of the title (name, picture,
     * year, at best the description). Nothing of it can be played.
     */
    val hint: MetaDetail? = null,
    /** The first one known stays: a newer one, or another addon's, would flash in its place. */
    val backdrop: String? = null,
    val error: String? = null,
    /** Seasons in display order; empty for movies and for series without season numbers. */
    val seasons: List<Int> = emptyList(),
    val season: Int? = null,
    val episodes: List<Video> = emptyList(),
    /** When the videos of [meta] came or come out, by id. */
    val dates: Map<String, EpisodeDate> = emptyMap(),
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
    private var warmJob: Job? = null
    /** The address [warmSoon] asked last. */
    private var warmed: String? = null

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
                // Another addon was quicker than the one whose details are to be shown: its own until then.
                if (event is CoreEvent.MetaEarly && event.kind == kind && event.id == id && _state.value.meta == null) {
                    seasonIsGuess = true
                    show(event.meta, fromDevice = false)
                    refreshLocal()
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
            _state.update { TitleCache.hint(kind, id).let { hint -> it.copy(hint = hint, backdrop = hint?.background) } }
            load(quiet = false)
            if (Platform.current.isOnline()) showSaved()
        } else {
            // Opened a while ago: shown as it was then, and brought up to date behind it.
            seasonIsGuess = true
            // (The picture of the title in its row stands behind a television's page already.)
            if (onTv) _state.update { it.copy(backdrop = TitleCache.hint(kind, id)?.background) }
            viewModelScope.launch {
                show(known, fromDevice = false)
                refreshLocal()
            }
            load(quiet = true)
        }
    }

    /** Opened on another day: shown as it was then, unless its addon is quicker. */
    private fun showSaved() {
        viewModelScope.launch {
            var place: LibraryItem? = null
            val saved = try {
                val core = CoreProvider.await()
                place = withContext(ioDispatcher) { core.titleState(id) }.item
                core.savedMeta(kind, id)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                null
            }
            if (saved == null || _state.value.meta != null) return@launch
            seasonIsGuess = true
            show(saved, fromDevice = false, place = place)
            refreshLocal()
        }
    }

    /** [DetailState.backdrop] cannot be loaded. */
    fun backdropFailed() = _state.update { it.copy(backdrop = it.meta?.background) }

    /** [fresh]: not what the addons answered a while ago. */
    fun load(quiet: Boolean = false, fresh: Boolean = false) {
        loadJob?.cancel()
        stale = false
        loadJob = viewModelScope.launch {
            if (!quiet) _state.update { it.copy(loading = true, error = null) }
            try {
                val marksBefore = marks.snapshot()
                val core = CoreProvider.await()
                if (fresh) core.forgetAnswers()
                val place = withContext(ioDispatcher) { core.titleState(id) }.item
                placeAtLoad = stopOf(place)
                val meta = core.meta(kind, id)
                // The details are the authority again: on the episodes (`Video.watched`) and on a
                // movie (`MetaDetail.watched`, from its library item, also a hidden one). That
                // flag is not used for a series: it stays set once anything of it was watched.
                // A mark set while they were on their way is newer than they are and stays.
                marksBefore.forEach { (videoId, watched) -> marks.remove(videoId, watched) }
                TitleCache.loaded(kind, id, meta)
                val newSeason = seasonIsGuess
                seasonIsGuess = false
                show(meta, fromDevice = false, newSeason, place)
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

    /** [newSeason]: the season to show is chosen anew; otherwise the one shown stays. [place]: where the library says it was stopped, for the bar under Resume. */
    private suspend fun show(meta: MetaDetail, fromDevice: Boolean, newSeason: Boolean = false, place: LibraryItem? = null) {
        val movieId = (meta.defaultVideoId ?: meta.id).takeIf { meta.videos.size <= 1 }
        val channel = isChannel(meta)
        val datesOf = { episodeDates(meta.videos, Clock.System.now(), DeviceOffset) }
        // While there is a page to look at, its thread is left alone; the first time nothing is shown before they are there.
        val dates = if (_state.value.meta == null) datesOf() else withContext(Dispatchers.Default) { datesOf() }
        _state.update { old ->
            val seasons = if (channel) emptyList() else meta.videos.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))
            val resumeSeason = meta.videos.firstOrNull { it.id == meta.resumeVideoId }?.season
            val nextSeason = if (resumeSeason == null) nextToWatch(meta.videos, Clock.System.now())?.season else null
            val season = old.season?.takeIf { it in seasons && !newSeason } ?: (resumeSeason ?: nextSeason)?.takeIf { it in seasons } ?: seasons.firstOrNull()
            old.copy(
                loading = false, meta = meta, error = null, seasons = seasons, season = season,
                episodes = episodesOf(meta, seasons, season, channel), dates = dates, inLibrary = meta.inLibrary, channel = channel,
                movieWatched = movieId != null && (marks[movieId] ?: meta.watched),
                fromDevice = fromDevice, backdrop = old.backdrop ?: meta.background,
                resumeDurationMs = place?.takeIf { it.positionMs > 0 }?.durationMs ?: old.resumeDurationMs,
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
        val last = if (videoId == null) null else try {
            withContext(ioDispatcher) { CoreProvider.await().lastStream(metaId, videoId)?.takeIf { it.playable } }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            null
        }
        _state.update { if (it.meta?.id == metaId) it.copy(directVideoId = videoId.takeIf { last != null }) else it }
        // One tap starts this video: the player finds its subtitles ready.
        if (last != null && videoId != null) AddonSubtitles.prefetch(kind, videoId, last)
        warmSoon(last.takeIf { !s.fromDevice && !s.channel && !Kinds.hasLogo(s.meta.kind) && LiveTitles.shared.of(metaId) == null })
    }

    /**
     * Who stays on the page presses the big button next, which plays [last]. Its server is asked for the
     * beginning, once for each link. Not while the player is in front: some servers let one film at a time be read.
     */
    private fun warmSoon(last: StreamItem?) {
        warmJob?.cancel()
        val link = (last?.source as? StreamSource.Url)?.url ?: return
        if (link == warmed) return
        warmJob = viewModelScope.launch {
            delay(WARMS_AFTER_MS)
            if (!visible || !Platform.current.isOnline()) return@launch
            // (A downloaded one plays from the device.)
            val here = withContext(ioDispatcher) { runCatching { CoreProvider.await().downloadBadges(last.metaId).any { it.videoId == last.videoId && it.state == DownloadState.COMPLETED } }.getOrDefault(false) }
            if (here || !visible) return@launch
            warmed = link
            Platform.current.warm(link, last.headers)
        }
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

internal fun targetOf(meta: MetaDetail, video: Video?): StreamsTarget {
    val code = episodeCode(video?.season, video?.episode)
    val subtitle = when {
        video == null -> meta.releaseInfo ?: meta.year?.toString()
        code != null -> "$code - ${video.title}"
        else -> video.title
    }
    return StreamsTarget(title = meta.name, subtitle = subtitle, snapshot = snapshotOf(meta, video), released = video?.released, notOut = video?.notOutYet(meta.videos, Clock.System.now()) ?: false)
}

/** A channel or a station: its page has one video, whatever the addon lists. */
internal fun channelTargetOf(meta: MetaDetail): StreamsTarget =
    StreamsTarget(title = meta.name, subtitle = null, snapshot = snapshotOf(meta, null).copy(videoId = meta.channelVideoId()), channel = true)

/** The downloaded file of [target]'s video, for the player. */
internal fun offlineRequest(target: StreamsTarget, file: OfflineFile): PlayRequest {
    val m = target.snapshot
    return PlayRequest(
        url = file.filePath, title = target.title, subtitle = target.subtitle,
        kind = m.kind, metaId = m.metaId, videoId = m.videoId,
        poster = m.poster, season = m.season, episode = m.episode,
    )
}

/** How long the page of a title is looked at before the film its big button starts is asked for. */
private const val WARMS_AFTER_MS = 600L

/** ... and before the streams are, where there is none to start. */
private const val PREPARES_AFTER_MS = 400L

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

    if (LocalDesk.current != null) {
        DeskTitle(app, vm, streams, kind, onOpenDownloads)
        return
    }
    when {
        meta == null && state.loading -> if (onTv) Show(null, Plan.Film) else BlankPage(kind, onBack)
        meta == null -> Column(Modifier.fillMaxSize()) {
            // (Its name and picture, known from the page before, would stand behind the message.)
            if (onTv) Show(null, Plan.Dark) else ScreenHeader("", onBack = onBack)
            MessageBox(Icons.Rounded.CloudOff, "Could not open this title", detail = if (onTv) state.error?.let(::asSentence) else state.error, actionLabel = "Try again", onAction = { vm.load() })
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
            // On a television "Resume" goes on with the next episode, too, without the list of streams.
            val straight = onTv && !direct && online && isSeries && primaryId != null && primaryId == meta.resumeVideoId
            val playPrimary: () -> Unit = if (state.channel) ({ streams.startChannel(channelTargetOf(meta), atOnce = onTv) }) else ({
                val target = targetOf(meta, primaryEpisode)
                if (primaryOffline != null) PlayerLauncher.play(offlineRequest(target, primaryOffline)) else streams.resume(target, wish = if (straight) app.smartPrefs.value.wishFor(target.snapshot, meta.runtime) else null)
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
            val marks = remember(vm, app) { MarkMenu({ vm.state.value.meta?.videos.orEmpty() }) { videos, watched -> vm.setWatched(videos, watched, app::say) } }
            val markIcons = rememberMarkIcons()
            val arrowIcon = rememberVectorPainter(Icons.Rounded.Download)
            val remote = rememberRemotePlace()
            val light = rememberPulse(moving = !ready)
            // One moment for all rows: what is out does not change while the page is looked at.
            val now = remember(meta.id) { Clock.System.now() }
            val notOut = if (!onTv) emptySet() else remember(state.episodes, now) { state.episodes.filter { it.notOutYet(meta.videos, now) }.mapTo(HashSet()) { it.id } }
            // The list of versions opens next, most of the time: its addons are asked while the page is still read.
            val listNext = canPlay && !direct && !straight && online && !fromDevice && !state.channel
            LaunchedEffect(primaryId, listNext) {
                if (!listNext) return@LaunchedEffect
                delay(PREPARES_AFTER_MS)
                val target = targetOf(vm.state.value.meta ?: return@LaunchedEffect, primaryEpisode)
                if (!target.notOut) streams.prepare(target)
            }
            DisposableEffect(streams) { onDispose { streams.dropPrepared() } }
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
                listOfNotNull(verb, if (onTv) episodeWords(primaryEpisode?.season, primaryEpisode?.episode) else episodeCode(primaryEpisode?.season, primaryEpisode?.episode)).joinToString(" ")
            }
            val actions = if (fromDevice) emptyList() else buildList {
                add(
                    TitleAction(
                        "Library", if (onTv) (if (state.inLibrary) House.libraryOn else House.library) else if (state.inLibrary) Icons.Rounded.Check else Icons.Rounded.Add, if (state.inLibrary) Palette.Amber else Palette.TextDim,
                        state = if (state.inLibrary) "In your library" else "Not in your library", does = if (state.inLibrary) "Remove from the library" else "Add to the library",
                        enabled = !state.libraryBusy,
                    ) { vm.toggleLibrary(app::say) },
                )
                if (state.channel) {
                    if (onTv && canPlay) add(TitleAction("Streams", Icons.AutoMirrored.Rounded.List, spoken = "Other versions") { streams.open(channelTargetOf(meta)) })
                    return@buildList
                }
                // A film has no episode row to carry its download and its mark.
                if (!isSeries) {
                    if (canPlay && primaryId != null) add(
                        downloadAction(
                            arrowState(primaryQueued.takeIf { primaryOffline == null }, done = primaryOffline != null, starting = offlineKey(meta.id, primaryId) in picking),
                            onDownload = { download(null) },
                            onPress = { primaryQueued?.let { app.pressDownload(it.id) } },
                            onShow = onOpenDownloads,
                            menu = downloadActions(app, primaryQueued.takeIf { primaryOffline == null }),
                        ),
                    )
                    // Played again part of the way (Resume): in progress, not watched.
                    // The mark settles it (and ends the Resume).
                    val watched = state.movieWatched && meta.resumePositionMs <= 0
                    add(
                        TitleAction(
                            "Watched", if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline, if (watched) Palette.Amber else Palette.TextDim,
                            state = if (watched) "Watched" else "Not watched", does = if (watched) "Mark as not watched" else "Mark as watched",
                        ) { vm.setWatched(null, !watched, app::say) },
                    )
                }
                // The whole season with one press, as far as it is out and not here yet.
                else if (onTv) {
                    val missing = state.episodes.filter { video -> video.id !in notOut && video.id !in queueByVideo && offlineKey(meta.id, video.id).let { it !in offlineFiles && it !in picking } }
                    if (missing.isNotEmpty()) add(
                        TitleAction(if (missing.size == 1) "Download 1 episode" else "Download ${missing.size} episodes", House.download) { app.smartDownloadAll(missing.map { targetOf(meta, it).snapshot }, meta.runtime) },
                    )
                }
                meta.trailerUrl?.let { trailer ->
                    add(TitleAction("Trailer", Icons.Rounded.Movie, spoken = "Trailer. Opens ${placeOf(trailer)}") { if (!uriHandler.openOutside(trailer)) app.say("No app can open the trailer") })
                }
                // The last: whether it is there turns out a moment later.
                if (canPlay && (direct || straight)) add(TitleAction("Streams", Icons.AutoMirrored.Rounded.List, spoken = "Other streams") { streams.open(targetOf(meta, primaryEpisode)) })
            }
            // (Online: its addon does not answer, or no longer knows the title.)
            val why = if (!fromDevice) null else if (online) "Could not load the details." else "You are offline."
            // Offline, a downloaded episode plays at once (its streams cannot be asked).
            val openEpisode = { video: Video ->
                val file = offlineFiles[offlineKey(meta.id, video.id)]
                if (file != null && (fromDevice || !online)) PlayerLauncher.play(offlineRequest(targetOf(meta, video), file))
                else streams.open(targetOf(meta, video))
            }
            val fetchEpisode = { video: Video ->
                val item = queueByVideo[video.id]
                if (item == null) download(video) else app.pressDownload(item.id)
            }
            if (onTv) TvTitle(
                meta, meta.front(state.backdrop, onNow, resumeLeft.takeIf { it > 0 && !isSeries && !state.channel }?.let { formatEta(it / 1000) }), ready,
                play = if (canPlay) PlayState(label, starting, if (resumeLeft > 0 && !state.channel) resumeMs.toFloat() / state.resumeDurationMs else 0f, resumeLeft.takeIf { it > 0 && isSeries }?.let { formatEta(it / 1000) }, playPrimary) else null,
                actions, why, state.seasons, state.season, vm::selectSeason, state.episodes, primaryEpisode,
                stateOf = { video ->
                    val out = video.id !in notOut
                    val file = offlineFiles[offlineKey(meta.id, video.id)]
                    val queued = queueByVideo[video.id]
                    val day = remember(video.released, now) { releasedAt(video.released)?.let { (if (it > now) "Out " else "") + releaseDay(it, now, DeviceOffset).let { day -> if (day.last().isDigit()) day.substringAfter(' ') else day } } } ?: if (out) null else "Not out yet"
                    val left = timeLeft(state, video.id).takeIf { it > 0 }?.let { formatEta(it / 1000) }
                    val note = when {
                        file != null -> listOfNotNull("Downloaded", left).joinToString(", ")
                        queued == null -> left ?: if (video.watched) "Watched" else null
                        queued.state == DownloadState.FAILED -> "Download failed"
                        queued.state == DownloadState.PAUSED -> "Download paused"
                        else -> "Downloading ${(queued.progress * 100).toInt()}%"
                    }
                    val fetch = if (fromDevice || !out || file != null) null else when (queued?.state) {
                        null -> "Download"
                        DownloadState.FAILED -> "Retry the download"
                        DownloadState.PAUSED -> "Resume the download"
                        else -> "Pause the download"
                    }
                    val icon = when (queued?.state) { null -> House.download; DownloadState.FAILED -> House.retry; DownloadState.PAUSED -> House.play; else -> House.pause }
                    val cancel = queued?.takeIf { fetch != null }?.let { item -> RowAction("Cancel the download", danger = true, icon = House.close) { app.askCancel(item) } }
                    val marks = remember(meta.videos, video) { if (fromDevice) emptyList() else markChoices(meta.videos, video, now) }
                    // (Offline that is what OK does.)
                    val fromHere = file?.takeIf { online && !fromDevice }?.let { RowAction("Play download", icon = House.play) { PlayerLauncher.play(offlineRequest(targetOf(meta, video), it)) } }
                    EpisodeState(day, note, !out, listOfNotNull(fromHere, fetch?.let { RowAction(it, icon = icon) { fetchEpisode(video) } }, cancel) + (if (out || video.watched) marks else emptyList()).map { RowAction(it.label, icon = House.watched) { vm.setWatched(it.videos, it.watched, app::say) } })
                },
                onEpisode = openEpisode,
            )
            val about: LazyListScope.() -> Unit = {
                item(key = "hero", contentType = "hero") {
                    Hero(meta, state.backdrop, waiting = !ready, onBack, state.channel, vm::backdropFailed) { if (list.firstVisibleItemIndex > 0) 1f else list.firstVisibleItemScrollOffset / it }
                }
                if (why != null) {
                    item(key = "saved", contentType = "saved") {
                        Row(
                            Modifier.padding(horizontal = PageSide, vertical = 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .background(Palette.Slate).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = Palette.TextDim, modifier = Modifier.size(18.dp))
                            Text(
                                why,
                                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                            )
                        }
                    }
                }
                item(key = "actions", contentType = "actions") {
                    // As high as the buttons that take its place.
                    if (!ready) BlankActions(if (kind == "series") 2 else 4, Modifier.pulse(light).loading())
                    // (With the title over them.)
                    else Column(Modifier.fillMaxWidth().wholeInView(above = heroHeight())) {
                        if (canPlay) {
                            Button(
                                onClick = playPrimary, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.remotePlace(remote, "watch", first = true).padding(horizontal = PageSide, vertical = 8.dp).widthIn(max = ActionsWidth).fillMaxWidth().heightIn(min = BigButtonHeight),
                            ) {
                                if (starting) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, color = LocalContentColor.current, modifier = Modifier.size(20.dp))
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (canPlay && resumeLeft > 0 && !state.channel) {
                            // Where Resume picks up: how far, and how much is left.
                            Row(
                                Modifier.padding(horizontal = PageSide).padding(bottom = 6.dp).widthIn(max = ActionsWidth).fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RoundProgress(resumeMs.toFloat() / state.resumeDurationMs, Modifier.weight(1f), color = Palette.Amber, height = 4.dp)
                                Text(formatEta(resumeLeft / 1000), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, maxLines = 1)
                            }
                        }
                        if (!fromDevice) TitleActions(actions)
                    }
                }
                if (onNow != null) {
                    item(key = "now", contentType = "now") {
                        Column(Modifier.padding(horizontal = PageSide, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("On now: ${onNow.title}", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            onNow.next?.let { Text("Next: $it", style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                item(key = "about", contentType = "about") {
                    if (ready || !meta.description.isNullOrBlank()) About(meta) else BlankAbout(Modifier.pulse(light))
                }
            }
            val hasSeasons = state.seasons.size > 1 || (state.seasons.size == 1 && state.episodes.isNotEmpty())
            val seasons = @Composable { place: Modifier ->
                SideRow(place, spacing = 8.dp) {
                    items(state.seasons, key = { it }) { season ->
                        FilterChip(
                            selected = season == state.season,
                            onClick = { vm.selectSeason(season) },
                            label = { Text(if (season == 0) "Specials" else "Season $season") },
                            colors = amberChip(),
                        )
                    }
                }
            }
            val episodes: LazyListScope.() -> Unit = {
                if (!ready && kind == "series") item(key = "blank", contentType = "blank") { BlankEpisodes(Modifier.pulse(light)) }
                if (hasSeasons) item(key = "seasons", contentType = "seasons") { seasons(Modifier.padding(top = 8.dp)) }
                items(state.episodes, key = { it.id }, contentType = { "episode" }) { video ->
                    val file = offlineFiles[offlineKey(meta.id, video.id)]
                    EpisodeRow(
                        video = video,
                        date = state.dates[video.id],
                        showPicture = meta.background ?: meta.poster,
                        queued = queueByVideo[video.id],
                        offline = file,
                        onClick = { openEpisode(video) },
                        marks = marks.takeIf { !fromDevice },
                        markIcons = markIcons,
                        arrowIcon = arrowIcon,
                        picking = offlineKey(meta.id, video.id) in picking,
                        onDownload = if (fromDevice) null else ({ fetchEpisode(video) }),
                        downloadMenu = downloadActions(app, queueByVideo[video.id].takeIf { file == null }),
                    )
                }
            }
            if (!onTv) {
                OnDeskKey(DeskKeys.refresh) { if (streams.state.value.target == null) vm.load(quiet = true, fresh = true) }
                LazyColumn(Modifier.fillMaxSize().scrolls(list), state = list, contentPadding = PaddingValues(bottom = 32.dp), cacheWindow = picturesAhead(list)) {
                    about()
                    episodes()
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
    }

    StreamsSheet(app, streams, onOpenDownloads = {
        streams.close()
        onOpenDownloads()
    })
}

/** What its title card says. A live channel: what is on now. */
private fun MetaDetail.front(backdrop: String?, now: OnNow?, left: String?): Front {
    val seasons = videos.mapNotNull { it.season }.filter { it > 0 }.distinct().size
    return Front(
        id, kind, name.ifBlank { "No title" }, backdrop, poster, logo,
        if (now != null) listOf(now.title) else listOfNotNull(
            releaseInfo?.trimEnd('-', '–') ?: year?.toString(), if (seasons > 0) (if (seasons == 1) "1 season" else "$seasons seasons") else left ?: runtime, genres.firstOrNull(),
        ),
        rating = imdbRating?.takeIf { it.isNotBlank() }, description = now?.next?.let { "Next: $it" } ?: description?.trim(),
    )
}

/** The page of a title of which nothing is known yet. */
@Composable
private fun BlankPage(kind: String, onBack: () -> Unit) {
    val light = rememberPulse()
    Box(Modifier.fillMaxSize().clipToBounds()) {
        Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).pulse(light).loading()) {
            Box(Modifier.fillMaxWidth().height(heroHeight()).then(if (onTv) Modifier else Modifier.background(Brush.verticalGradient(listOf(Palette.Slate, Palette.Ink)))), contentAlignment = Alignment.BottomStart) {
                Column(Modifier.padding(horizontal = PageSide, vertical = 8.dp)) {
                    BlankLine(MaterialTheme.typography.headlineMedium, 220.dp)
                    BlankLine(MaterialTheme.typography.bodyMedium, 130.dp)
                }
            }
            BlankActions(if (kind == "series") 2 else 4)
            BlankAbout()
            if (kind == "series") BlankEpisodes()
        }
        IconButton(onClick = onBack, modifier = Modifier.statusBarsPadding().padding(horizontal = ButtonSide, vertical = PageTop - 4.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
    }
}

@Composable
private fun BlankAbout(modifier: Modifier = Modifier) = Column(modifier.padding(horizontal = PageSide, vertical = 6.dp)) {
    val lines = if (onTv) LineWidth else (windowDp().width - 40).dp
    BlankLine(MaterialTheme.typography.bodySmall, 150.dp, Modifier.padding(bottom = 8.dp))
    for (part in listOf(0.96f, 1f, 0.9f, 0.5f)) BlankLine(MaterialTheme.typography.bodyMedium, lines * part)
}

@Composable
private fun BlankEpisodes(modifier: Modifier = Modifier) = Column(modifier.padding(top = 8.dp)) {
    Row(Modifier.padding(horizontal = PageSide).height(48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { repeat(2) { Blank(Modifier.size(88.dp, 32.dp)) } }
    repeat(4) {
        Row(Modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 14.dp, top = 8.dp, bottom = 8.dp).height(EpisodeButtons), Arrangement.spacedBy(12.dp)) {
            Blank(Modifier.width(128.dp).aspectRatio(16f / 9f))
            Column {
                BlankLine(MaterialTheme.typography.titleSmall, 130.dp)
                BlankLine(MaterialTheme.typography.labelSmall, 60.dp)
                BlankLine(MaterialTheme.typography.bodySmall, 150.dp)
            }
        }
    }
}

/** At most 280 dp, and less than half of a low window (a phone on its side), so the description and the buttons are not pushed off the screen. On a television the picture is beside the buttons, and not above them. */
@Composable
private fun heroHeight(): Dp = if (onTv) 196.dp else (windowDp().height * 0.45f).dp.coerceIn(170.dp, 280.dp)

/** As long as lines can be read. */
private val LineWidth: Dp get() = if (onTv) 640.dp else Dp.Unspecified

@Composable
private fun Hero(meta: MetaDetail, backdrop: String?, waiting: Boolean, onBack: () -> Unit, channel: Boolean, onBackdropFailed: () -> Unit, gone: (height: Float) -> Float) {
    val low = windowDp().height < 480 || onTv
    val heroHeight = heroHeight()
    Box(Modifier.fillMaxWidth().height(heroHeight)) {
        val logo = channel || Kinds.hasLogo(meta.kind)
        // Down to the description: the rows of the list that follow lie over it. It has faded when this row has gone, and it with it.
        if (onTv) SidePicture(
            meta.kind, backdrop, meta.poster ?: meta.logo, meta.name,
            Modifier.align(Alignment.TopEnd).wrapContentHeight(Alignment.Top, unbounded = true).fillMaxWidth(0.64f).aspectRatio(16f / 9f)
                .graphicsLayer { alpha = (1f - gone(heroHeight.toPx())).coerceIn(0f, 1f) },
            logo = logo, soft = true, waiting = waiting, foot = true, onFailed = onBackdropFailed,
        ) else WidePicture(
            meta.kind, backdrop, meta.poster ?: meta.logo, meta.name, Modifier.fillMaxSize(), logo = logo,
            soft = true, waiting = waiting, onFailed = onBackdropFailed,
        )
        if (!onTv) Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Palette.Ink.copy(alpha = 0.4f), 0.35f to Color.Transparent, 1f to Palette.Ink),
            ),
        )
        // The status bar's white clock and icons stay readable over a bright backdrop.
        if (!onTv) Box(
            Modifier.fillMaxWidth().height(96.dp).background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))),
        )
        OverPicture(Icons.AutoMirrored.Rounded.ArrowBack, "Back", Modifier.statusBarsPadding().padding(4.dp), onBack)
        TitleMenu(meta, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp))
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 8.dp)) {
            NameAndFacts(meta, channel, lines = if (low) 2 else 3)
        }
    }
}

@Composable
private fun NameAndFacts(meta: MetaDetail, channel: Boolean, lines: Int) {
    Text(meta.name, style = MaterialTheme.typography.headlineMedium, maxLines = lines, overflow = TextOverflow.Ellipsis)
    val facts = if (channel) "" else listOfNotNull(
        meta.releaseInfo ?: meta.year?.toString(),
        meta.runtime,
        meta.imdbRating?.takeIf { it.isNotBlank() }?.let { "IMDb $it" },
    ).joinToString("  ·  ")
    if (facts.isNotBlank()) Text(facts, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
}

@Composable
private fun About(meta: MetaDetail) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = PageSide, vertical = 6.dp).widthIn(max = LineWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (meta.genres.isNotEmpty()) {
            Names(meta.genres.take(4), meta.linksOf("genres"), MaterialTheme.typography.bodySmall, Palette.TextFaint, separator = "  ·  ")
        }
        val description = meta.description
        if (!description.isNullOrBlank()) {
            var cut by rememberSaveable(description) { mutableStateOf(false) }
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) cut = it.hasVisualOverflow },
                modifier = Modifier.clickable(enabled = cut) { expanded = !expanded },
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

/** The arrow and the check of an episode, one above the other. */
private val EpisodeButtons = 100.dp

/**
 * An episode: tap opens the streams. At the end the arrow downloads it (the app picks the
 * stream) and shows how far that is, and the check marks the episode watched or not. One that is
 * not out has nothing to download or to mark yet.
 */
@Composable
private fun EpisodeRow(
    video: Video,
    date: EpisodeDate?,
    /** For an episode without a picture of its own. */
    showPicture: String?,
    queued: DownloadItem?,
    offline: OfflineFile?,
    onClick: () -> Unit,
    /** Null: it cannot be marked. */
    marks: MarkMenu?,
    markIcons: MarkIcons,
    arrowIcon: Painter,
    picking: Boolean,
    onDownload: (() -> Unit)?,
    downloadMenu: List<RowAction>,
) {
    val notOut = date?.notOut == true
    val check = marks.takeIf { !notOut || video.watched }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).rightClick { check?.ask(video, it) }.padding(start = 20.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(rowWidth(128.dp)).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small)) {
            val number = video.episode?.toString().orEmpty()
            EpisodeArtwork(video.thumbnail, showPicture, number, Modifier.fillMaxSize(), number = number)
            if (video.progress > 0f && !video.watched) ThinProgress(video.progress, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                listOfNotNull(video.episode?.let { "$it." }, video.title).joinToString(" "),
                style = MaterialTheme.typography.titleSmall, color = if (notOut) Palette.TextDim else Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (date?.day != null) Text(date.day, style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            val overview = video.overview
            if (!overview.isNullOrBlank()) {
                Text(overview, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (offline == null && queued?.state == DownloadState.FAILED) Text("Download failed", style = MaterialTheme.typography.labelSmall, color = Palette.Rose)
        }
        // One above the other: beside each other they would leave the text no room on a phone.
        Column(Modifier.width(48.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (onDownload != null && (!notOut || queued != null || offline != null)) {
                DownloadArrow(
                    arrowState(queued, done = offline != null, starting = picking),
                    spoken = listOfNotNull(episodeCode(video.season, video.episode), video.title).joinToString(" "),
                    enabled = true, onClick = onDownload, menu = rememberRowMenu(downloadMenu), icon = arrowIcon, outlined = false,
                )
            }
            if (check != null) WatchedCheck(video, check, markIcons)
        }
    }
}
