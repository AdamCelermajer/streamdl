package dev.streamdl.app.ui.streams

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.AddonSubtitles
import dev.streamdl.app.player.CoreNextUpSource
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.episodeBefore
import dev.streamdl.app.player.openStream
import dev.streamdl.app.player.opensAtOnce
import dev.streamdl.app.player.pickNextStream
import dev.streamdl.app.torrents.Torrents
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the sheet lists streams for: one movie or one episode. */
data class StreamsTarget(
    val title: String,
    val subtitle: String?,
    val snapshot: MetaSnapshot,
    /** A live channel or a station: nothing of it can be downloaded. */
    val channel: Boolean = false,
    /** When the episode came or comes out, as its addon says it. */
    val released: String? = null,
    /** Nobody can have it yet; addons then answer with nothing, or with all kinds of errors. */
    val notOut: Boolean = false,
)

data class StreamsState(
    val target: StreamsTarget? = null,
    val sections: List<StreamSection> = emptyList(),
    /** [StreamSection.key] of the one addon to show; null: all of them. */
    val addon: String? = null,
    val loading: Boolean = false,
    /** Shown inside the sheet (a snackbar would be hidden behind it). */
    val notice: String? = null,
    /** Id of the stream row whose link is being got (the row that was tapped). */
    val resolvingId: String? = null,
    /** `StreamItem.id` -> `streamKey(stream)`: which download belongs to which row. */
    val keys: Map<String, String> = emptyMap(),
    /** Stream keys of the finished downloads of this video. */
    val doneKeys: Set<String> = emptySet(),
    /** `streamKey` of the stream this video was last played with: its row is tagged "Last played" (what Resume starts). */
    val lastKey: String? = null,
    /** For a channel: what was played, as its formats can share one key. */
    val lastSource: StreamSource? = null,
    /** The video whose last stream is being started without the sheet (Resume). */
    val directVideoId: String? = null,
)

/** A stream's link may be signed for a while only: a list that was prepared is not shown when it is older. */
private const val PREPARED_FOR_MS = 3 * 60_000L

private val NO_8K get() = "This ${if (Platform.current.isTv) "TV" else "device"} cannot play 8K"

/** So many films of one list are asked for before OK is pressed ([StreamsViewModel.rest]). */
private const val RESTS_AT_MOST = 3

/** A list of streams that was asked for before anybody opened it ([StreamsViewModel.prepare]). [state]: what the sheet would show of it by now. */
private class Prepared(val id: Long, val at: Long, var state: StreamsState) {
    /** What was asked over a network that is gone may never be answered. */
    private val network = Platform.current.network()

    /** The addons that could not answer, by address. */
    val failed: Set<String> get() = state.sections.filter { !it.pending && it.error != null }.mapTo(HashSet()) { it.addonUrl }

    /** Worth opening: its addons are still being asked, there is something, or some have answered and only [failed] have to be asked again. */
    val good: Boolean get() = network == Platform.current.network() &&
        (state.loading || state.sections.any { it.streams.isNotEmpty() } || failed.size in 1..<state.sections.size)
}

/** The request [id] for the addons at [urls] alone, which had failed when the list was opened. */
private class Again(val id: Long, val urls: Set<String>)

class StreamsViewModel(private val clock: () -> Long = ::monotonicMillis) : ViewModel() {
    private val _state = MutableStateFlow(StreamsState())
    val state: StateFlow<StreamsState> = _state

    // No buffer: a request is handed over only while the screen takes it (it is in front). A
    // sender that still waits is cancelled by [cancelPlay] when the screen is left, so nothing
    // is kept that would open the player when the user comes back.
    private val plays = Channel<PlayRequest>(Channel.RENDEZVOUS)
    /** The screen starts the player with an Activity context. */
    val playRequests: Flow<PlayRequest> = plays.receiveAsFlow()

    /** Completed once the event collector is subscribed: events are not replayed. */
    private val ready = CompletableDeferred<StreamCore>()

    @Volatile
    private var currentId = 0L
    /** Nobody sees it. Once it is opened its id is the [currentId], and this is null. */
    private var prepared: Prepared? = null
    /** Belongs to the list that is open, beside [currentId]. */
    private var again: Again? = null
    private var playJob: Job? = null
    /** The run of [play] that set the spinner: only that run takes it away again. */
    private var playRun: Any? = null
    private var directJob: Job? = null

    /** The links that were asked for since the list was opened, because the remote rested on them or OK was pressed. */
    private val asked = HashSet<String>()

    init {
        viewModelScope.launch {
            val core = try {
                CoreProvider.await()
            } catch (t: Throwable) {
                ready.completeExceptionally(t)
                return@launch
            }
            core.events.onSubscription { ready.complete(core) }.collect { onEvent(core, it) }
        }
    }

    private suspend fun onEvent(core: StreamCore, event: CoreEvent) {
        when (event) {
            is CoreEvent.StreamsStarted -> if (event.requestId != again?.id) {
                change(event.requestId) { it.copy(sections = startSections(event.addonNames, event.addonUrls)) }
            }
            is CoreEvent.StreamsLoaded -> if (isWanted(event.requestId)) {
                val all = event.group.streams
                val group = event.group.copy(streams = all.distinctBy { it.id })
                val keys = if (event.group.keys.size == all.size) {
                    all.indices.associate { all[it].id to event.group.keys[it] }
                } else {
                    withContext(Dispatchers.Default) { group.streams.associate { it.id to runCatching { core.streamKey(it) }.getOrDefault("") } }
                }
                change(event.requestId) { it.copy(sections = it.sections.answered(group), keys = it.keys + keys) }
            }
            is CoreEvent.StreamsFinished -> {
                // Each of the two requests of a list ends for its own addons.
                val two = again?.takeIf { event.requestId == currentId || event.requestId == it.id }
                change(event.requestId) { state ->
                    val sections = state.sections.finished { two == null || (it.addonUrl in two.urls) == (event.requestId == two.id) }
                    state.copy(loading = sections.any { it.pending }, sections = sections)
                }
                if (event.requestId == two?.id) again = null
            }
            // Other addons are asked now, or for somebody else.
            is CoreEvent.AddonsChanged, is CoreEvent.AccountChanged, is CoreEvent.ProfilesChanged -> dropPrepared()
            is CoreEvent.OfflineLibraryChanged -> _state.value.target?.let { loadDoneKeys(core, it) }
            else -> Unit
        }
    }

    private fun isWanted(id: Long) = id == currentId || id == again?.id || id == prepared?.id

    /** What the request [id] brought: for the list that is open, or for the one that is [prepared]; else for nobody. */
    private fun change(id: Long, change: (StreamsState) -> StreamsState) {
        if (id == currentId || id == again?.id) _state.update(change) else prepared?.takeIf { it.id == id }?.let { it.state = change(it.state) }
    }

    /** Which streams of this video are already downloaded (their rows show the "done" arrow). */
    private suspend fun loadDoneKeys(core: StreamCore, target: StreamsTarget) {
        val m = target.snapshot
        val done = try {
            withContext(ioDispatcher) {
                core.downloadBadges(m.metaId)
                    .filter { it.videoId == m.videoId && it.state == DownloadState.COMPLETED }
                    .mapNotNullTo(HashSet()) { it.streamKey?.takeIf(String::isNotEmpty) }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            return
        }
        _state.update { if (it.target.sameVideo(target)) it.copy(doneKeys = done) else it }
    }

    /** Which row Resume would start: the stream this video was last played with (memory or a local file, no network). */
    private suspend fun loadLastKey(core: StreamCore, target: StreamsTarget) {
        val m = target.snapshot
        var source: StreamSource? = null
        val key = try {
            withContext(ioDispatcher) {
                core.lastStream(m.metaId, m.videoId)?.let {
                    if (Kinds.isOnAir(m.kind)) source = it.source
                    core.streamKey(it)
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            null
        }
        _state.update { if (it.target.sameVideo(target)) it.copy(lastKey = key?.takeIf(String::isNotEmpty), lastSource = source) else it }
    }

    /** Something was played: another stream may be the last one now. */
    fun lookAtLast() {
        val target = _state.value.target ?: return
        viewModelScope.launch { ready.await().let { loadLastKey(it, target) } }
    }

    private fun StreamsTarget?.sameVideo(other: StreamsTarget) = this?.snapshot?.videoId == other.snapshot.videoId

    /** Opens [target]. If its streams are the ones shown, only what is known of the title is new. */
    fun show(target: StreamsTarget) {
        if (_state.value.target.sameVideo(target)) _state.update { it.copy(target = target) } else open(target)
    }

    /**
     * Asks for the streams of [target] now, as its list is likely to be opened next: [open] shows what has come by then.
     * Only the addons' lists: no link of a stream is got. The screen drops it when it is left ([dropPrepared]).
     */
    fun prepare(target: StreamsTarget) {
        if (_state.value.target.sameVideo(target) || prepared?.isFor(target) == true) return
        dropPrepared()
        val id = newRequestId()
        prepared = Prepared(id, clock(), StreamsState(target = target, loading = true))
        viewModelScope.launch {
            try {
                val core = ready.await()
                // (Opened meanwhile, it still has to be asked for.)
                if (!isWanted(id)) return@launch
                val m = target.snapshot
                withContext(ioDispatcher) { core.requestStreams(id, m.kind, m.metaId, m.videoId) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                change(id) { it.copy(loading = false, notice = t.userMessage()) }
            }
        }
    }

    private fun Prepared.isFor(target: StreamsTarget) = state.target.sameVideo(target) && clock() - at < PREPARED_FOR_MS

    /** Nobody is going to open it, or not with these addons. */
    fun dropPrepared() {
        prepared?.let { cancel(it.id) }
        prepared = null
    }

    /** [notice]: a stream did not play, so the addons are asked for new links. */
    fun open(target: StreamsTarget, notice: String? = null, fresh: Boolean = notice != null) {
        stopRequest()
        val ahead = prepared?.takeIf { !fresh && notice == null && it.good && it.isFor(target) }
        if (ahead == null) dropPrepared()
        prepared = null
        val id = ahead?.id ?: newRequestId()
        currentId = id
        // Asked again for the same video: the addon that was chosen stays.
        val addon = _state.value.takeIf { it.target == target }?.addon
        asked.clear()
        // What has come is shown at once; who failed is asked again, and nobody else.
        val more = ahead?.failed?.takeIf { it.isNotEmpty() }?.let { Again(newRequestId(), it) }
        again = more
        val start = ahead?.state?.let { if (more == null) it else it.copy(loading = true, sections = it.sections.askedAgain(more.urls)) }
        _state.value = (start ?: StreamsState(loading = true, notice = notice)).copy(target = target, addon = addon)
        // By the time a stream is picked the player has them.
        AddonSubtitles.prefetch(target.snapshot.kind, target.snapshot.videoId)
        viewModelScope.launch {
            try {
                val core = ready.await()
                if (currentId != id) return@launch
                val m = target.snapshot
                if (ahead == null) withContext(ioDispatcher) {
                    if (fresh) core.forgetAnswers()
                    core.requestStreams(id, m.kind, m.metaId, m.videoId)
                }
                if (more != null) withContext(ioDispatcher) { core.requestStreamsOf(more.id, m.kind, m.metaId, m.videoId, more.urls.toList()) }
                loadDoneKeys(core, target)
                loadLastKey(core, target)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (currentId == id) _state.update { it.copy(loading = false, sections = it.sections.finished(), notice = t.userMessage()) }
            }
        }
    }

    /** Reloads the streams of the open target (e.g. after an addon was installed). */
    fun reload() {
        _state.value.target?.let { open(it, fresh = true) }
    }

    /** Shows the streams of one addon alone; null: of all. */
    fun choose(addon: String?) = _state.update { it.copy(addon = addon) }

    fun close() {
        stopRequest()
        _state.value = StreamsState()
    }

    private fun stopRequest() {
        playJob?.cancel()
        playJob = null
        directJob?.cancel()
        directJob = null
        val ids = listOfNotNull(currentId.takeIf { it != 0L }, again?.id)
        currentId = 0
        again = null
        ids.forEach(::cancel)
    }

    private fun cancel(id: Long) {
        if (!ready.isCompleted) return
        // Not on viewModelScope: must also run when the ViewModel is being cleared.
        CoroutineScope(ioDispatcher).launch {
            runCatching { ready.await().cancelStreams(id) }
        }
    }

    /**
     * [stream] is the stream [playable] was resolved from: the player notes it as this video's
     * last stream once the file is loaded (`PlayRequest.stream`). Null: the player resolves it.
     */
    private fun playRequest(target: StreamsTarget, stream: StreamItem?, playable: PlayableStream?, orStreams: Boolean = false): PlayRequest {
        val m = target.snapshot
        return PlayRequest(
            url = playable?.url.orEmpty(), headers = playable?.headers.orEmpty(),
            title = target.title, subtitle = target.subtitle,
            kind = m.kind, metaId = m.metaId, videoId = m.videoId,
            poster = m.poster, season = m.season, episode = m.episode,
            stream = stream, orStreams = orStreams,
        )
    }

    /**
     * Hands the stream to the player: with its link, or at once where that takes a while
     * ([opensAtOnce]); the player then shows how it goes. The stream is not noted as this
     * video's last one (for Resume) here: a link that then fails to open would replace a good
     * one. The player does that once the file is loaded.
     */
    private suspend fun start(core: StreamCore, target: StreamsTarget, stream: StreamItem, orStreams: Boolean = false) {
        val playable = if (opensAtOnce(stream)) null else core.resolveStream(stream)
        // The screen was left while the link was resolved: nothing may start any more.
        currentCoroutineContext().ensureActive()
        // Its server answers while the player is still being opened. (A station can be called a movie: LiveTitles knows it.)
        if (playable != null && isFilm(target)) Platform.current.warm(playable.url, playable.headers, chosen = true) else Platform.current.cool()
        plays.send(playRequest(target, stream, playable, orStreams))
    }

    private fun isFilm(target: StreamsTarget) = !target.channel && !Kinds.hasLogo(target.snapshot.kind) && LiveTitles.shared.of(target.snapshot.metaId) == null

    /**
     * A television: the remote has rested on [stream] for a moment, so it is likely to be played. The link of a debrid service leads to
     * the film only after a second or two: it is asked now. Only for a film the service has ready, as its addon says: asked for another
     * one it would begin to fetch it. And only for a few of a list: each can leave an entry in the account there.
     */
    fun rest(stream: StreamItem) {
        val state = _state.value
        val target = state.target ?: return
        val link = (stream.source as? StreamSource.Url)?.url ?: return
        if (!stream.playable || !isFilm(target) || state.resolvingId != null || state.doneKeys.isNotEmpty() || factsOf(stream, target.title).cached != true || isTooLarge(target, stream)) return
        if (asked.size < RESTS_AT_MOST && asked.add(link)) Platform.current.warm(link, stream.headers)
    }

    private fun isTooLarge(target: StreamsTarget, stream: StreamItem) = isLargerThan4K(stream, target.snapshot.name) && !Platform.current.plays8K

    /** Opens the player with the stream, or with another version of an 8K film where the device cannot play that. */
    fun play(stream: StreamItem) = play(stream, elsewhere = false)

    /** The row's menu, "Open in another app": the link is got here, and handed over. */
    fun openElsewhere(stream: StreamItem) = play(stream, elsewhere = true)

    private fun play(chosen: StreamItem, elsewhere: Boolean) {
        val target = _state.value.target ?: return
        val tooLarge = !elsewhere && isTooLarge(target, chosen)
        val stream = if (tooLarge) upTo4K(_state.value.sections.flatMap { it.streams }, target.snapshot) else chosen
        if (stream == null) return notice("$NO_8K, and there is no other version here")
        val instead = if (tooLarge) "$NO_8K, so this one plays: ${describePick(stream, target.snapshot.name).ifEmpty { "another version" }}" else null
        // (The remote is still on it when the player is there.)
        (stream.source as? StreamSource.Url)?.let { asked += it.url }
        playJob?.cancel()
        val run = Any()
        playRun = run
        playJob = viewModelScope.launch {
            try {
                if (!Torrents.gate.before(stream, watching = true)) return@launch
                _state.update { it.copy(resolvingId = stream.id, notice = instead) }
                val core = ready.await()
                if (elsewhere) {
                    val playable = core.openStream(stream)
                    Platform.current.cool()
                    OtherPlayer.open(playRequest(target, stream, playable))?.let(::notice)
                } else {
                    start(core, target, stream)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(notice = t.userMessage()) }
            } finally {
                // A newer run has its own spinner and banner.
                if (playRun === run) _state.update { it.copy(resolvingId = null) }
            }
        }
    }

    /**
     * Resume: starts the stream this video was last played with, without the sheet. The sheet
     * opens instead when there is no such stream, or when it cannot be played any more.
     * [orPage]: asked for away from the title's page, where there is no sheet: that page opens
     * instead, with the streams of this video and without a word about the last one.
     * [wish]: a video that was not played yet starts, too ([firstOf]).
     * Returns what is on its way: over when the player has it, or the streams are shown.
     */
    fun resume(target: StreamsTarget, orPage: Boolean = false, wish: SmartWish? = null): Job? {
        directJob?.takeIf { it.isActive }?.let { return it }
        val page = { PlayerLauncher.requestOtherStreams(playRequest(target, stream = null, playable = null)) }
        val m = target.snapshot
        directJob = viewModelScope.launch {
            _state.update { it.copy(directVideoId = m.videoId) }
            // What to do after this job is over (opening the sheet cancels it).
            var then: (() -> Unit)? = null
            var last: StreamItem? = null
            try {
                val core = ready.await()
                last = withContext(ioDispatcher) { core.lastStream(m.metaId, m.videoId) }?.takeIf { it.playable } ?: wish?.let { firstOf(core, target, it) }
                if (last == null) {
                    then = if (orPage) page else ({ open(target) })
                } else if (isTooLarge(target, last)) {
                    then = if (orPage) page else ({ open(target, notice = "$NO_8K. Choose another version", fresh = false) })
                } else if (Torrents.gate.before(last, watching = true)) {
                    start(core, target, last, orStreams = orPage)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                then = if (orPage) page else ({ open(target, notice = if (last == null) t.userMessage() else "The ${if (wish == null) "last " else ""}stream does not answer: ${t.userMessage()}") })
            } finally {
                _state.update { if (it.directVideoId == m.videoId) it.copy(directVideoId = null) else it }
            }
            directJob = null
            then?.invoke()
        }
        return directJob
    }

    /**
     * What a video that was never played starts with: the stream that goes on with that of the episode before it
     * ([pickNextStream]), else the best one by [wish]. Null: none fits.
     */
    private suspend fun firstOf(core: StreamCore, target: StreamsTarget, wish: SmartWish): StreamItem? {
        val m = target.snapshot
        val before = if (m.episode == null) null else CoreNextUpSource.episodes(m.kind, m.metaId)?.let { episodeBefore(it, m.videoId) }
        val last = before?.let { CoreNextUpSource.lastStream(m.metaId, it.id) }
        fun goesOn(streams: List<StreamItem>) = last?.let { pickNextStream(streams, it) }?.takeUnless { isTooLarge(target, it) }
        val streams = gatherStreams(core, m, enough = { goesOn(it) != null }) { it.playable && isAcceptable(it.copy(downloadable = true), wish) }
        return goesOn(streams) ?: withContext(Dispatchers.Default) { watchable(streams).let { it[pickStream(it.keys.toList(), wish)] } }
    }

    /** Those that play, by how the rules of the smart download see them: one that is only watched need not be one that can be saved. */
    private fun watchable(streams: List<StreamItem>) = streams.filter { it.playable }.associateBy { it.copy(downloadable = true) }

    /**
     * Starts the best stream there is, by the rules of the smart download ([wish]); of a channel its first one. When none
     * fits, the list of streams says why.
     */
    fun watch(target: StreamsTarget, wish: SmartWish) {
        if (directJob?.isActive == true) return
        val m = target.snapshot
        val listed = _state.value.takeIf { it.target == target }
        directJob = viewModelScope.launch {
            _state.update { it.copy(directVideoId = m.videoId, notice = null) }
            // Opening the list cancels this job: done after it.
            var problem: String? = null
            try {
                val core = ready.await()
                val streams = listed?.takeIf { !it.loading }?.sections?.flatMap { it.streams }
                    ?: gatherStreams(core, m, enough = { target.channel && watchable(it).isNotEmpty() }) { it.playable && isAcceptable(it.copy(downloadable = true), wish) }
                val best = withContext(Dispatchers.Default) {
                    val usable = watchable(streams)
                    val best = if (target.channel) usable.keys.firstOrNull() else pickStream(usable.keys.toList(), wish)
                    if (best == null) problem = if (usable.isEmpty()) "None of these streams can be played".takeIf { streams.isNotEmpty() } else whyNothingFits(usable.keys.toList(), wish)
                    usable[best]
                }
                if (best != null && Torrents.gate.before(best, watching = true)) start(core, target, best)
                if (best != null) return@launch
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                problem = t.userMessage()
            } finally {
                _state.update { if (it.directVideoId == m.videoId) it.copy(directVideoId = null) else it }
            }
            directJob = null
            if (_state.value.target == target) notice(problem) else open(target, notice = problem, fresh = false)
        }
    }

    /**
     * A channel or a station: starts its stream when there is just one, else shows the list. With [atOnce] one of
     * several starts, too: the one it was last played with, else the first.
     */
    fun startChannel(target: StreamsTarget, atOnce: Boolean = false) {
        if (directJob?.isActive == true) return
        val m = target.snapshot
        directJob = viewModelScope.launch {
            _state.update { it.copy(directVideoId = m.videoId) }
            // Opening the sheet cancels this job: done after it.
            var then: (() -> Unit)? = { open(target) }
            try {
                val core = ready.await()
                val found = gatherStreams(core, m, enough = { if (atOnce) it.any(StreamItem::playsHere) else it.size > 1 }) { it.playable }
                val one = if (atOnce) usual(core, m, found.filter(StreamItem::playsHere)) else found.singleOrNull()?.takeIf { it.playable }
                if (one != null && Torrents.gate.before(one, watching = true)) {
                    start(core, target, one)
                    then = null
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                then = { open(target, notice = t.userMessage()) }
            } finally {
                _state.update { if (it.directVideoId == m.videoId) it.copy(directVideoId = null) else it }
            }
            directJob = null
            then?.invoke()
        }
    }

    private suspend fun usual(core: StreamCore, video: MetaSnapshot, streams: List<StreamItem>): StreamItem? = withContext(ioDispatcher) {
        val last = core.lastStream(video.metaId, video.videoId)
        // (Two formats of a channel can have one name, and one key: what is played tells them apart.)
        streams.firstOrNull { last != null && it.source == last.source && it.addonUrl == last.addonUrl }
            ?: streams.firstOrNull { last != null && it.description == last.description && core.streamKey(it) == core.streamKey(last) }
            ?: streams.firstOrNull()
    }

    /**
     * Stops what is on its way to the player. The screen calls it as soon as it is no longer in
     * front: a link that becomes ready after that must not open the player, not now and not
     * when the user comes back.
     */
    fun cancelPlay() {
        playJob?.cancel()
        playJob = null
        directJob?.cancel()
        directJob = null
        // The channel keeps nothing (no buffer); this holds also if it is ever given one.
        while (plays.tryReceive().isSuccess) {
            // dropped
        }
    }

    fun notice(message: String?) {
        _state.update { it.copy(notice = message) }
    }

    override fun onCleared() {
        stopRequest()
        dropPrepared()
    }
}
