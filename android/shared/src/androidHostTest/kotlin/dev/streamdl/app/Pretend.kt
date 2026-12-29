package dev.streamdl.app

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.User
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.platform.AppPlatform
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayRequest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The core of the tests that open pages: [FakeCore], but its addons answer when the test says so. There is one in a process. */
object PretendCore : StreamCore by FakeCore() {
    /** The streams last played, by video. */
    val played = ConcurrentHashMap<String, StreamItem>()

    override fun lastStream(metaId: String, videoId: String): StreamItem? = played[videoId]
    override suspend fun resolveStream(stream: StreamItem) = PlayableStream((stream.source as StreamSource.Url).url, stream.headers)

    override val events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)

    /** What was asked of it, in this order: "streams 7 tt1", "again 8 tt1 [address]", "stop 7", "forget", "ahead tt1", "left tt1", "saved home". */
    val asked = CopyOnWriteArrayList<String>()

    override fun requestStreams(requestId: Long, kind: String, metaId: String, videoId: String) {
        asked += "streams $requestId $videoId"
        if (noAnswer) error("no connection")
    }

    override fun requestStreamsOf(requestId: Long, kind: String, metaId: String, videoId: String, addonUrls: List<String>) {
        asked += "again $requestId $videoId $addonUrls"
        if (noAnswer) error("no connection")
    }

    /** There is no way to any addon. */
    @Volatile var noAnswer = false

    override fun cancelStreams(requestId: Long) { asked += "stop $requestId" }
    override fun forgetAnswers() { asked += "forget" }

    /** What a look ahead at a title brings, once it is there. */
    val ahead = ConcurrentHashMap<String, CompletableDeferred<MetaDetail>>()

    override suspend fun lookAhead(kind: String, id: String): MetaDetail {
        asked += "ahead $id"
        return try {
            ahead.getOrPut(id) { CompletableDeferred() }.await()
        } catch (e: CancellationException) {
            asked += "left $id"
            throw e
        }
    }

    /** What Home had the last time, and who is there now. */
    var savedRows: suspend () -> List<HomeRow> = { emptyList() }
    var signedIn: User? = null

    override fun user(): User? = signedIn
    override suspend fun savedHome(): List<HomeRow> {
        asked += "saved home"
        return savedRows()
    }

    /** For a test's start: the one before asked its own things. */
    fun begin() {
        Platform.current = PretendPlatform
        CoreProvider.factory = { PretendCore }
        asked.clear()
        played.clear()
        ahead.clear()
        savedRows = { emptyList() }
        signedIn = null
        PretendPlatform.isTv = false
        PretendPlatform.online = true
        PretendPlatform.warmed.clear()
        PretendPlatform.chosen.clear()
        noAnswer = false
        PretendPlatform.cooled = 0
    }

    /** The ids of the requests for [videoId]'s streams. */
    fun requests(videoId: String): List<Long> = asked.map { it.split(' ') }.filter { it.size == 3 && it[2] == videoId }.map { it[1].toLong() }
}

object PretendPlatform : AppPlatform {
    override val appVersion = "0"
    override val isDebug = false
    override val name = "Test"
    override var isTv = false

    /** The films asked for ahead. */
    val warmed = CopyOnWriteArrayList<String>()
    override fun warm(url: String, headers: Map<String, String>, chosen: Boolean) {
        warmed += url
        if (chosen) this.chosen += url
    }

    /** Those of them that somebody has pressed Play for. */
    val chosen = CopyOnWriteArrayList<String>()

    /** How often they were given up for something else. */
    var cooled = 0
    override fun cool() { cooled++ }
    var online = true
    override fun isOnline() = online
    var net = 0
    override fun network() = net
    override fun observeOnline(): Flow<Boolean> = MutableStateFlow(true)
    override fun ensureDownloadsRunning() = Unit
    override fun cancelFinishedNotifications(downloadIds: List<String>) = Unit
    override fun play(request: PlayRequest) = Unit
    override val openDownloadsRequest: StateFlow<Boolean> = MutableStateFlow(false)
    override fun downloadsShown() = Unit
    override val imageCacheDir = ""
    override val downloadsLocationText: String? = null
    override fun settings(name: String): KeyValueStore = object : KeyValueStore {
        override fun getString(key: String): String? = null
        override fun putString(key: String, value: String?) = Unit
        override fun getBoolean(key: String, default: Boolean) = default
        override fun putBoolean(key: String, value: Boolean) = Unit
    }
}

/** A test whose steps run where the screens do: on the main thread. */
fun onMain(steps: suspend () -> Unit) = runBlocking { withTimeout(20_000) { withContext(Dispatchers.Main) { steps() } } }

/** Until [what] holds. */
suspend fun until(what: () -> Boolean) {
    while (!what()) delay(5)
}

/** Long enough for what must not happen to have happened. */
suspend fun aMoment() = delay(120)
