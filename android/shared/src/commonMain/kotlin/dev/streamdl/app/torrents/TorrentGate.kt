package dev.streamdl.app.torrents

import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.TorrentOptions
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A question for the user, shown by `TorrentQuestions` (ui/streams/TorrentDialogs.kt). */
class TorrentQuestion(
    val kind: Kind,
    /** [Kind.MOBILE_DATA]: the size of the video, if known. */
    val sizeBytes: Long?,
    val answer: (TorrentAnswer) -> Unit,
) {
    enum class Kind { FIRST_USE, MOBILE_DATA }
}

enum class TorrentAnswer { YES, NO }

/**
 * What stands between a tap on a torrent stream and the app fetching it: the notice before the
 * first one, and a question before one is watched on mobile data. Nothing is asked for other
 * streams, while torrents are off, and where the app has no torrent engine (iOS).
 */
class TorrentGate(
    private val store: TorrentPrefsStore,
    private val hasEngine: Boolean,
    private val isMetered: () -> Boolean,
    /** Tells the core. */
    private val apply: suspend (TorrentOptions) -> Unit,
) {
    private val _prefs = MutableStateFlow(store.load())
    val prefs: StateFlow<TorrentPrefs> = _prefs

    private val _question = MutableStateFlow<TorrentQuestion?>(null)
    /** What the user is asked right now. */
    val question: StateFlow<TorrentQuestion?> = _question

    /** One question at a time. */
    private val turn = Mutex()

    /** Torrents are fetched (or will be, once the notice is accepted). */
    val enabled: Boolean get() = hasEngine && _prefs.value.enabled

    /** Why a torrent stream cannot be used here. Null: it can. */
    val whyNot: String? get() = if (!hasEngine) "Torrents don't work on this device" else OFF.takeIf { !enabled }

    /** The app itself fetches this stream. */
    fun fetches(stream: StreamItem): Boolean = enabled && stream.source is StreamSource.Torrent

    /** A download of this stream has to wait for Wi-Fi now. */
    fun waitsForWifi(stream: StreamItem): Boolean = fetches(stream) && !_prefs.value.mobileData && isMetered()

    /** Changes the settings and tells the core. Both or neither: also when the caller is cancelled. */
    suspend fun set(prefs: TorrentPrefs) = withContext(NonCancellable) {
        apply(prefs.options())
        store.save(prefs)
        _prefs.value = prefs
    }

    /** Settings: no torrents from now on. */
    suspend fun turnOff() = set(_prefs.value.copy(enabled = false))

    /**
     * To be called before [stream] is watched ([watching]) or downloaded: asks what has to be
     * asked. False: the user said no. Cancelling it takes the question away.
     */
    suspend fun before(stream: StreamItem, watching: Boolean): Boolean {
        if (!fetches(stream)) return true
        return turn.withLock {
            if (fetches(stream) && !_prefs.value.accepted && !acceptNotice()) return@withLock false
            // A download on mobile data is not asked about: it waits for Wi-Fi.
            !watching || !waitsForWifi(stream) || ask(TorrentQuestion.Kind.MOBILE_DATA, sizeBytes = stream.sizeBytes) == TorrentAnswer.YES
        }
    }

    /**
     * The user told downloads of [queue] to go on. The core refuses torrents while the notice was not accepted; accepted, it goes on with
     * them by itself. True: it was accepted now.
     */
    suspend fun afterGoingOn(queue: List<DownloadItem>): Boolean = turn.withLock {
        val refused = queue.any { it.state == DownloadState.FAILED && it.error.orEmpty().startsWith(OFF) }
        refused && enabled && !_prefs.value.accepted && acceptNotice()
    }

    /** Settings: torrents are turned on, after the notice. */
    suspend fun turnOn() {
        turn.withLock {
            if (_prefs.value.accepted) set(_prefs.value.copy(enabled = true)) else acceptNotice()
        }
    }

    /** The notice. False: the user wants no torrents now. */
    private suspend fun acceptNotice(): Boolean {
        if (ask(TorrentQuestion.Kind.FIRST_USE) != TorrentAnswer.YES) return false
        set(_prefs.value.copy(enabled = true, accepted = true))
        return true
    }

    private suspend fun ask(kind: TorrentQuestion.Kind, sizeBytes: Long? = null): TorrentAnswer {
        val answer = CompletableDeferred<TorrentAnswer>()
        _question.value = TorrentQuestion(kind, sizeBytes) { answer.complete(it) }
        try {
            return answer.await()
        } finally {
            _question.value = null
        }
    }

    private companion object {
        /** The core's message begins with this too (downloads/queue.rs, `TORRENTS_OFF`). */
        const val OFF = "Torrents are off"
    }
}

/** The app's one [TorrentGate]: Settings, the streams sheet and the download buttons share it. */
object Torrents {
    val gate: TorrentGate by lazy {
        val platform = Platform.current
        TorrentGate(
            TorrentPrefsStore(platform.settings(TorrentPrefsStore.NAME)), platform.hasTorrentEngine, platform::isMetered,
            apply = { options -> CoreProvider.await().let { withContext(ioDispatcher) { it.setTorrentOptions(options) } } },
        )
    }
}
