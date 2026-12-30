package dev.streamdl.app.torrents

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

/** "Watch on mobile data?", shown by `TorrentQuestions` (ui/streams/TorrentDialogs.kt). */
class TorrentQuestion(
    /** The size of the video, if known. */
    val sizeBytes: Long?,
    val answer: (TorrentAnswer) -> Unit,
)

enum class TorrentAnswer { YES, NO }

/**
 * What stands between a tap on a torrent stream and the app fetching it: with
 * [dev.streamdl.app.Offered.wifiOnlyTorrents] a question before one is watched on mobile data. Nothing is asked for other
 * streams, and where the app has no torrent engine.
 */
class TorrentGate(
    private val store: TorrentPrefsStore,
    private val hasEngine: Boolean,
    private val isMetered: () -> Boolean,
    /** Tells the core. */
    private val apply: suspend (TorrentOptions) -> Unit,
    /** Torrents are downloaded only while the app is on screen. */
    private val needsApp: Boolean = false,
) {
    private val _prefs = MutableStateFlow(store.load())
    val prefs: StateFlow<TorrentPrefs> = _prefs

    private val _question = MutableStateFlow<TorrentQuestion?>(null)
    /** What the user is asked right now. */
    val question: StateFlow<TorrentQuestion?> = _question

    /** One question at a time. */
    private val turn = Mutex()

    /** Torrents are fetched. */
    val enabled: Boolean get() = hasEngine

    /** Why a torrent stream cannot be used here. Null: it can. */
    val whyNot: String? get() = "Torrents don't work on this device".takeIf { !hasEngine }

    /** The app itself fetches this stream. */
    fun fetches(stream: StreamItem): Boolean = enabled && stream.source is StreamSource.Torrent

    /** A download of this stream has to wait for Wi-Fi now. */
    fun waitsForWifi(stream: StreamItem): Boolean = fetches(stream) && !_prefs.value.mobileData && isMetered()

    /** What is said when [stream] of [name] is downloaded now. */
    fun startText(name: String, stream: StreamItem): String = when {
        waitsForWifi(stream) -> "$name waits for Wi-Fi"
        needsApp && fetches(stream) -> "$name downloads while the app is open"
        else -> "Downloading $name"
    }

    /** Changes the settings and tells the core. Both or neither: also when the caller is cancelled. */
    suspend fun set(prefs: TorrentPrefs) = withContext(NonCancellable) {
        apply(prefs.options())
        store.save(prefs)
        _prefs.value = prefs
    }

    /**
     * To be called before [stream] is watched ([watching]) or downloaded: asks what has to be
     * asked. False: the user said no. Cancelling it takes the question away.
     */
    suspend fun before(stream: StreamItem, watching: Boolean): Boolean {
        if (!fetches(stream)) return true
        return turn.withLock {
            // A download on mobile data is not asked about: it waits for Wi-Fi.
            !watching || !waitsForWifi(stream) || ask(stream.sizeBytes) == TorrentAnswer.YES
        }
    }

    private suspend fun ask(sizeBytes: Long?): TorrentAnswer {
        val answer = CompletableDeferred<TorrentAnswer>()
        _question.value = TorrentQuestion(sizeBytes) { answer.complete(it) }
        try {
            return answer.await()
        } finally {
            _question.value = null
        }
    }
}

/** The app's one [TorrentGate]: The streams sheet and the download buttons share it. */
object Torrents {
    val gate: TorrentGate by lazy {
        val platform = Platform.current
        TorrentGate(
            TorrentPrefsStore(platform.settings(TorrentPrefsStore.NAME)), platform.hasTorrentEngine, platform::isMetered,
            apply = { options -> CoreProvider.await().let { withContext(ioDispatcher) { it.setTorrentOptions(options) } } },
            needsApp = platform.torrentsNeedApp,
        )
    }
}
