package dev.streamdl.app.ui

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import dev.streamdl.app.ui.downloads.Presses
import dev.streamdl.app.ui.downloads.Press
import kotlin.concurrent.Volatile
import dev.streamdl.app.platform.monotonicMillis
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DiscoverQuery
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.User
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.OtherPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.account.Profiles
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.detail.TitleCache
import dev.streamdl.app.ui.streams.SmartPrefs
import dev.streamdl.app.ui.streams.SmartPrefsStore
import dev.streamdl.app.ui.streams.describePick
import dev.streamdl.app.ui.streams.gatherStreams
import dev.streamdl.app.ui.streams.isAcceptable
import dev.streamdl.app.ui.streams.missingSubtitles
import dev.streamdl.app.ui.streams.pickStreams
import dev.streamdl.app.ui.streams.whyNothingFits
import dev.streamdl.app.torrents.Torrents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import dev.streamdl.app.core.ioDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class OfflineFile(val downloadId: String, val filePath: String, val sizeBytes: Long = 0)

fun offlineKey(metaId: String, videoId: String) = "$metaId|$videoId"

/**
 * Activity-wide state every screen shares: the download queue, the offline library, storage,
 * the account, connectivity, and one-line messages for the snackbar.
 */
class AppViewModel : ViewModel() {

    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = _downloads

    private val _offline = MutableStateFlow<OfflineLibrary?>(null)
    val offline: StateFlow<OfflineLibrary?> = _offline

    /** "metaId|videoId" -> the finished download, for badges and offline playback. */
    private val _offlineFiles = MutableStateFlow<Map<String, OfflineFile>>(emptyMap())
    val offlineFiles: StateFlow<Map<String, OfflineFile>> = _offlineFiles

    private val _storage = MutableStateFlow<StorageStats?>(null)
    val storage: StateFlow<StorageStats?> = _storage

    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    /** False until the core has said who is signed in. */
    private val _userKnown = MutableStateFlow(false)
    val userKnown: StateFlow<Boolean> = _userKnown

    private val appPrefs = Platform.current.settings("app")

    val profiles = Profiles(viewModelScope, appPrefs)

    /** The app is new here and nobody is signed in: it opens on the welcome page. Null: not known yet. */
    private val _firstStart = MutableStateFlow(if (appPrefs.getBoolean(WELCOMED, false)) false else null)
    val firstStart: StateFlow<Boolean?> = _firstStart

    /** The welcome page is done: signed in, or going on as a guest. It does not come again. */
    fun welcomed() {
        appPrefs.putBoolean(WELCOMED, true)
        _firstStart.value = false
    }

    private val _online = MutableStateFlow(Platform.current.isOnline())
    val online: StateFlow<Boolean> = _online

    private val _coreError = MutableStateFlow<String?>(null)
    val coreError: StateFlow<String?> = _coreError

    private val _isFake = MutableStateFlow(false)
    val isFake: StateFlow<Boolean> = _isFake

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages

    /**
     * Download id -> `DownloadItem.streamKey`, of every download seen in the queue since the app
     * started. A finished download leaves the queue; this keeps telling which stream row it
     * came from (`DownloadBadge.streamKey` does that across restarts, once it is stored).
     */
    private val _streamKeys = MutableStateFlow<Map<String, String>>(emptyMap())
    val streamKeys: StateFlow<Map<String, String>> = _streamKeys

    /** Set by "See all" on a Home row; the Discover screen takes it once. */
    val pendingDiscover = MutableStateFlow<DiscoverQuery?>(null)

    private val _tabReselected = MutableSharedFlow<String>(extraBufferCapacity = 1)
    /** The route of a tab that was tapped while it is the one shown: its screen goes back to its top. */
    val tabReselected: SharedFlow<String> = _tabReselected

    fun tabReselected(route: String) {
        _tabReselected.tryEmit(route)
    }

    /** The account is being pulled. */
    private var catchingUp = false
    private var caughtUpAt: TimeMark? = null
    /** The offline library changed: read at once, and when it changes many times in a row (videos on the move) not each time. */
    private val libraryChanges = Channel<Unit>(Channel.CONFLATED)
    private var storageJob: Job? = null
    @Volatile
    private var storageAt = 0L

    init {
        viewModelScope.launch {
            val core = try {
                CoreProvider.await()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _coreError.value = t.userMessage()
                profiles.unknown()
                // The app says so, not the welcome page.
                if (_firstStart.value == null) _firstStart.value = false
                return@launch
            }
            _isFake.value = core.isFake
            launch {
                for (change in libraryChanges) {
                    reloadOffline(core)
                    delay(LIBRARY_EVERY_MS)
                }
            }
            core.events
                .onSubscription {
                    reloadAll(core)
                    catchUp()
                }
                .collect { event ->
                    when (event) {
                        is CoreEvent.DownloadsChanged -> {
                            setDownloads(event.items)
                            if (event.items.any { it.state == DownloadState.DOWNLOADING }) reloadStorageSoon(core)
                        }
                        is CoreEvent.OfflineLibraryChanged -> libraryChanges.trySend(Unit)
                        is CoreEvent.AccountChanged -> {
                            if (event.user?.id != _user.value?.id) TitleCache.clear()
                            _user.value = event.user
                        }
                        is CoreEvent.ProfilesChanged -> profiles.read(core)
                        else -> Unit
                    }
                }
        }
        viewModelScope.launch {
            Platform.current.observeOnline().catch { }.collect {
                _online.value = it
                // (What was watched without one is sent by the core.)
                if (it) catchUp()
            }
        }
    }

    private fun setDownloads(items: List<DownloadItem>) {
        _downloads.value = items
        presses.seen(items)
        val known = _streamKeys.value
        if (items.any { it.streamKey.isNotEmpty() && known[it.id] != it.streamKey }) {
            _streamKeys.update { old -> old + items.filter { it.streamKey.isNotEmpty() }.associate { it.id to it.streamKey } }
        }
    }

    /**
     * What was watched or changed on another device is pulled, and what could not be sent from here is
     * sent: at the start, whenever the user comes back to the app, and now and then while it is in sight
     * (`AppRoot`). Silent: a failure only means the app shows what it had (pull-to-refresh on Home and
     * Library asks again, with a message). Nothing on screen moves when there is nothing new.
     */
    fun catchUp() {
        if (catchingUp || !_online.value || _user.value == null || caughtUpAt?.let { it.elapsedNow() < CATCH_UP_PAUSE } == true) return
        catchingUp = true
        viewModelScope.launch {
            try {
                CoreProvider.await().sync()
                caughtUpAt = TimeSource.Monotonic.markNow()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            } finally {
                catchingUp = false
            }
        }
    }

    private suspend fun reloadAll(core: StreamCore) {
        try {
            profiles.read(core)
            withContext(ioDispatcher) {
                _user.value = core.user()
                setDownloads(core.downloads())
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
        }
        _userKnown.value = true
        // Somebody who was signed in before there was a welcome page does not get to see it.
        if (_firstStart.value == null) if (_user.value != null) welcomed() else _firstStart.value = true
        reloadOffline(core)
    }

    private suspend fun reloadOffline(core: StreamCore) {
        try {
            withContext(ioDispatcher) {
                val library = core.offlineLibrary()
                _offline.value = library
                _offlineFiles.value = buildMap {
                    library.shows.forEach { show ->
                        show.seasons.forEach { season ->
                            season.episodes.forEach { put(offlineKey(show.metaId, it.videoId), OfflineFile(it.downloadId, it.filePath, it.sizeBytes)) }
                        }
                    }
                    library.movies.forEach { put(offlineKey(it.metaId, it.videoId), OfflineFile(it.downloadId, it.filePath, it.sizeBytes)) }
                }
                val moved = _storage.value?.moving == true
                _storage.value = core.storageStats()
                // It goes on when the app is left, as a download does.
                if (!moved && _storage.value?.moving == true) ensureWork()
                storageAt = monotonicMillis()
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (_offline.value == null) _offline.value = OfflineLibrary(emptyList(), emptyList())
        }
    }

    /**
     * While something downloads, the storage figures move without any library change: read them
     * again, but not more than every few seconds (the core walks the downloads folder for it).
     */
    private fun reloadStorageSoon(core: StreamCore) {
        // Only while a screen shows them (Downloads, Settings).
        if (_storage.subscriptionCount.value == 0 || storageJob?.isActive == true) return
        if (monotonicMillis() - storageAt < STORAGE_EVERY_MS) return
        storageJob = viewModelScope.launch {
            try {
                _storage.value = withContext(ioDispatcher) { core.storageStats() }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            } finally {
                storageAt = monotonicMillis()
            }
        }
    }

    fun say(message: String) {
        _messages.tryEmit(message)
    }

    /** Runs a core call off the main thread; a failure becomes a snackbar message. */
    private fun act(after: (() -> Unit)? = null, block: suspend (StreamCore) -> Unit) {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                withContext(ioDispatcher) { block(core) }
                after?.invoke()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                say(t.userMessage())
            }
        }
    }

    private fun ensureWork() = Platform.current.ensureDownloadsRunning()

    private val presses = Presses()
    private val pressing = Mutex()

    /** The button of a download: pauses it, lets it go on, or tries it again. Quick presses are carried out one after the other. */
    fun pressDownload(id: String) {
        val press = downloads.value.firstOrNull { it.id == id }?.let(presses::next) ?: return
        act(after = if (press == Press.Pause) null else ::ensureWork) { core ->
            try {
                pressing.withLock {
                    when (press) {
                        Press.Pause -> core.pauseDownload(id)
                        Press.Resume -> core.resumeDownload(id)
                        Press.Retry -> core.retryDownload(id)
                    }
                }
                // (Tried again and failed at once: the next press tries again too.)
                if (press == Press.Retry) withContext(Dispatchers.Main) { presses.forget(id) }
            } catch (t: Throwable) {
                withContext(NonCancellable + Dispatchers.Main) { presses.forget(id) }
                throw t
            }
        }
    }

    private val _cancelling = MutableStateFlow<DownloadItem?>(null)

    /** The download the user is asked about: is it to be cancelled? */
    val cancelling: StateFlow<DownloadItem?> = _cancelling

    fun askCancel(item: DownloadItem?) {
        _cancelling.value = item
    }

    fun pause(id: String) = act { it.pauseDownload(id) }
    fun resume(id: String) = act(after = ::ensureWork) { it.resumeDownload(id) }
    fun retry(id: String) = act(after = ::ensureWork) { it.retryDownload(id) }
    fun cancel(id: String) = act { it.cancelDownload(id) }
    fun pauseAll() = act { it.pauseAllDownloads() }
    fun resumeAll() = act(after = ::ensureWork) { it.resumeAllDownloads() }

    /** The diary of the downloads, to be sent to somebody who can help. */
    fun withDownloadLog(use: (String) -> Unit) = act {
        val log = it.downloadLog()
        withContext(Dispatchers.Main) { use(log) }
    }

    // A deleted download's "Download finished" notification goes too: it would open a file
    // that is no longer there.
    fun deleteOffline(ids: List<String>) = act(after = { Platform.current.cancelFinishedNotifications(ids) }) { it.deleteOffline(ids) }

    /** A download's menu, "Open in another app". */
    fun openElsewhere(request: PlayRequest) {
        viewModelScope.launch {
            try {
                OtherPlayer.open(request)?.let(::say)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                say(t.userMessage())
            }
        }
    }

    /** Videos can be moved and deleted outside the app: asked when the list comes into view. */
    fun refreshLibrary() {
        viewModelScope.launch {
            try {
                CoreProvider.await().refreshLibrary()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    /** Settings, "Folder": [change] says what went wrong, or null. */
    fun changeFolder(change: suspend (DownloadFolder) -> String?) {
        val folder = Platform.current.downloadFolder ?: return
        viewModelScope.launch {
            try {
                change(folder)?.let(::say)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                say(t.userMessage())
            }
        }
    }

    /** The downloads that are in other folders go to the one that is used now. */
    fun moveLibrary() = act { core ->
        val moved = core.moveLibrary()
        if (moved > 0) say(if (moved == 1) "1 video moved" else "$moved videos moved")
    }

    fun stopMoving() = act { it.stopMovingLibrary() }

    /** A download's menu, "Share". */
    fun shareVideo(request: PlayRequest) {
        viewModelScope.launch { Platform.current.shareVideo(request)?.let(::say) }
    }

    fun deleteTitle(metaId: String) {
        val library = _offline.value
        val ids = library?.let { lib ->
            lib.shows.filter { it.metaId == metaId }.flatMap { show -> show.seasons.flatMap { season -> season.episodes.map { it.downloadId } } } +
                lib.movies.filter { it.metaId == metaId }.map { it.downloadId }
        }.orEmpty()
        act(after = { Platform.current.cancelFinishedNotifications(ids) }) { it.deleteOfflineTitle(metaId) }
    }

    /**
     * "Remove" on a Continue watching poster: the title leaves the row on every device of the
     * account (Stremio's "Dismiss"); it stays in the library with its watched marks.
     */
    fun dismissContinueWatching(item: LibraryItem) =
        act(after = { say("${item.name} removed from Continue watching") }) { it.dismissContinueWatching(item.id) }

    /** Queues the stream the user picked. [onResult] gets null on success (or when the user said no to torrents), else the reason. */
    fun startDownload(stream: StreamItem, meta: MetaSnapshot, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            try {
                val core = CoreProvider.await()
                if (!Torrents.gate.before(stream, watching = false)) {
                    onResult(null)
                    return@launch
                }
                val id = queue(core) { startDownload(stream, meta) }
                onResult(null)
                if (Platform.current.torrentsNeedApp && Torrents.gate.fetches(stream)) say(Torrents.gate.startText(episodeCode(meta.season, meta.episode) ?: meta.name, stream))
                saveSubtitles(core, id, stream, meta)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                onResult(t.userMessage())
            }
        }
    }

    private suspend fun queue(core: StreamCore, start: suspend StreamCore.() -> String): String {
        val id = core.start()
        ensureWork()
        // The queue event may have been sent before this call returned.
        setDownloads(withContext(ioDispatcher) { core.downloads() })
        return id
    }

    /**
     * The subtitles that go with a download, in the languages chosen in Settings. For one with
     * none the core asks once more at the end of the download; the file can have its own, too.
     */
    private suspend fun saveSubtitles(core: StreamCore, downloadId: String, stream: StreamItem, video: MetaSnapshot, quiet: Boolean = false) {
        val languages = _smartPrefs.value.subtitles
        // No addon: the developer's test clip.
        if (languages.isEmpty() || stream.addonUrl.isEmpty()) return
        try {
            core.saveSubtitles(downloadId, languages.joinToString(","))
            if (quiet) return
            val saved = withContext(ioDispatcher) { core.savedSubtitles(video.metaId, video.videoId) }
            missingSubtitles(languages, saved.map { it.lang }, episodeCode(video.season, video.episode) ?: video.name)?.let(::say)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
        }
    }

    // ------------------------------------------------------------------------------------
    // Smart download: the best stream within the user's limits, picked by the app
    // ------------------------------------------------------------------------------------

    private val smartStore by lazy { SmartPrefsStore(Platform.current.settings("downloads")) }
    private val _smartPrefs = MutableStateFlow(smartStore.load())
    val smartPrefs: StateFlow<SmartPrefs> = _smartPrefs

    fun setSmartPrefs(prefs: SmartPrefs) {
        _smartPrefs.value = prefs
        smartStore.save(prefs)
    }

    private val _picking = MutableStateFlow<Set<String>>(emptySet())
    /** The videos ([offlineKey]) a stream is being picked for. */
    val picking: StateFlow<Set<String>> = _picking

    /** A few episodes tapped one after the other: the addons are not all asked at once for each. */
    private val pickingSlots = Semaphore(4)

    /**
     * The download button of an episode or a movie: asks the addons, picks the best stream that
     * fits the settings ([smartPrefs]) and queues it, with its subtitles; the core goes on with
     * the next best one when that is of no use. It goes on when the
     * page is left. [onNothing] gets the reason when no stream fits (null: there are none), so
     * that the user can pick one: a limit is never exceeded without asking. [quiet]: one of many, its start is not said.
     */
    fun smartDownload(video: MetaSnapshot, runtime: String?, quiet: Boolean = false, onNothing: (String?) -> Unit): Job? {
        val key = offlineKey(video.metaId, video.videoId)
        if (key in _picking.value) return null
        if (!_online.value) {
            say("You are offline")
            return null
        }
        _picking.update { it + key }
        return viewModelScope.launch {
            val name = episodeCode(video.season, video.episode) ?: video.name
            try {
                val core = CoreProvider.await()
                val worked = withContext(ioDispatcher) { core.downloadedGroup(video.metaId) }
                val wish = _smartPrefs.value.wishFor(video, runtime).copy(worked = worked, linksFirst = Platform.current.torrentsNeedApp, enforceHlsLimit = true)
                val (streams, picked) = pickingSlots.withPermit {
                    val streams = withContext(Dispatchers.Default) {
                        gatherStreams(
                            // The release the others of this series are from: nothing better comes.
                            core, video, enough = { found -> worked != null && found.any { it.bingeGroup == worked && isAcceptable(it, wish) } },
                        ) { isAcceptable(it, wish) }
                    }
                    streams to withContext(Dispatchers.Default) { pickStreams(streams, wish) }
                }
                val stream = picked.firstOrNull()
                if (stream == null) {
                    onNothing(whyNothingFits(streams, wish, Torrents.gate.whyNot))
                    return@launch
                }
                if (!Torrents.gate.before(stream, watching = false)) return@launch
                val id = queue(core) { startBestDownload(picked, video, wish.maxHeight.toUInt(), wish.limitBytes?.toULong()) }
                _picking.update { it - key }
                val what = Torrents.gate.startText(name, stream)
                if (!quiet) say(listOf(what, describePick(stream, video.name)).filter { it.isNotEmpty() }.joinToString(": "))
                saveSubtitles(core, id, stream, video, quiet)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                say("$name was not downloaded: ${t.userMessage()}")
            } finally {
                _picking.update { it - key }
            }
        }
    }

    /** [smartDownload] for each of [episodes]. How many had no stream that fits is said once, at the end. */
    fun smartDownloadAll(episodes: List<MetaSnapshot>, runtime: String?) {
        if (!_online.value) return say("You are offline")
        fun many(count: Int) = if (count == 1) "1 episode" else "$count episodes"
        say("Downloading ${many(episodes.size)}")
        viewModelScope.launch {
            var missed = 0
            episodes.mapNotNull { smartDownload(it, runtime, quiet = true) { missed++ } }.joinAll()
            if (missed > 0) say("No stream fits your settings for ${many(missed)}")
        }
    }

    private companion object {
        const val STORAGE_EVERY_MS = 5_000L
        const val LIBRARY_EVERY_MS = 400L

        /** Going to another window and back is not a reason to ask the account each time. */
        val CATCH_UP_PAUSE = 20.seconds

        /** In the settings "app": the welcome page was answered. */
        const val WELCOMED = "welcomed"
    }
}
