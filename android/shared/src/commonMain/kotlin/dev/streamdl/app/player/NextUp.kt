package dev.streamdl.app.player

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.platform.isDownloadedFile
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.common.episodeCode
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** What [NextUp] asks the core and the platform for ([CoreNextUpSource]). */
interface NextUpSource {
    /** The episodes of a title. Null: not known. */
    suspend fun episodes(kind: String, metaId: String): EpisodeList?

    /** The finished download of a video, if its file is still on the device. */
    suspend fun download(metaId: String, videoId: String): String?

    /** The stream a video was last played from. */
    suspend fun lastStream(metaId: String, videoId: String): StreamItem?

    /** What one addon has for a video. Throws when the addon did not answer. */
    suspend fun streams(addonUrl: String, kind: String, metaId: String, videoId: String): List<StreamItem>

    suspend fun resolve(stream: StreamItem): PlayableStream

    /** What [resolve] gave is not played after all. */
    fun giveBack(url: String) {}

    /** Whether the user has to be asked before [stream] is fetched now (a torrent, on mobile data). */
    fun asksFirst(stream: StreamItem): Boolean = false

    fun isOnline(): Boolean

    fun prefetchSubtitles(kind: String, videoId: String, stream: StreamItem?)
}

/** What [NextUp] tells the player. [finished]: the episode that plays now counts as played to its end. */
interface NextUpPlayer {
    /** Play [request] in the place of what plays now. */
    fun playNext(request: PlayRequest, finished: Boolean)

    /** Close, and let the ui open the streams list of [request]'s video ([PlayerLauncher.requestOtherStreams]). */
    fun chooseNext(request: PlayRequest, finished: Boolean)

    /** The video is over and nothing comes after it: close. */
    fun closePlayer()

    /** [request] is likely to be played soon: what takes a while there can begin now. */
    fun warm(request: PlayRequest) {}

    /** It is not, after all. */
    fun cool() {}
}

/** The next episode as the button and the card name it. [picture], and [showPicture] where it has none: a link or a file, for `imageModel`. */
data class NextUpEpisode(val code: String?, val title: String, val picture: String?, val showPicture: String? = null) {
    val name: String get() = listOfNotNull(code, title.takeIf { it.isNotBlank() }).joinToString(" - ")
}

sealed interface NextUpCard {
    /** The next episode is ready to go on with. [seconds] until it starts by itself; null: only when asked to. */
    data class Offer(val seconds: Int?) : NextUpCard

    /** There is no stream of the same source for it: the user has to choose one. */
    data object Choose : NextUpCard

    /** It would be fetched over mobile data, which the user wants to be asked about: "Play now" is the yes. */
    data object MobileData : NextUpCard

    /** It was asked for, and its link is on the way. */
    data object Working : NextUpCard

    /** Many episodes started by themselves: is anybody still watching? */
    data object StillThere : NextUpCard

    /** No connection, and the next episode is not downloaded. */
    data object Offline : NextUpCard
}

/** [next]: the episode after the one that plays (the "Next episode" button), null when there is none to offer. */
data class NextUpState(val next: NextUpEpisode? = null, val card: NextUpCard? = null, val episodes: List<Video> = emptyList())

/**
 * "Next episode" of the player: finds the episode after the one that plays and, before that one
 * ends, what to play it from; offers it near the end and starts it. The player reports where it
 * is ([onPosition], [onEnded]) and does what it is told ([NextUpPlayer]).
 *
 * What the next episode is played from: its finished download; else the stream of the same
 * addon and `bingeGroup` ([pickNextStream]); else nothing: the user chooses in the streams list.
 *
 * Main thread only, like the player. The rules are in NextEpisodeRules.kt.
 */
class NextUp(
    private val scope: CoroutineScope,
    private val source: NextUpSource,
    private val player: NextUpPlayer,
    /** Settings: "Play next episode automatically". */
    private val autoplay: () -> Boolean,
    private val watching: StillWatching = StillWatching(),
    private val clock: () -> Long = ::monotonicMillis,
    private val now: () -> Instant = { Clock.System.now() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(NextUpState())
    val state: StateFlow<NextUpState> = _state.asStateFlow()

    /** The player is a small window (picture-in-picture): a question waits there until it is opened. */
    var small: Boolean = false

    private var request: PlayRequest? = null

    /** The stream of the episode that plays, or of the last one that was not a downloaded file. */
    private var lastStream: StreamItem? = null
    private var chapters: List<Chapter> = emptyList()
    private var episodes: EpisodeList? = null
    private var next: NextEpisode? = null

    private var loading: Job? = null
    private var search: Deferred<Found>? = null
    private var found: Found? = null
    private var foundAt = 0L

    /** What the player was told to [NextUpPlayer.warm]. */
    private var warmed: Found? = null

    /** The switch to the next episode is under way. */
    private var switching: Job? = null
    private var busy = false
    private var acceptedAt = Long.MIN_VALUE / 2

    /** The player is not on screen: nothing starts. [heldBack]: what was about to; true: asked for by hand. */
    private var active = true
    private var heldBack: Boolean? = null
    private var leftAt = now()

    private var positionMs = 0L
    private var durationMs = 0L

    /** Where the card came up in the credits: the countdown runs from there. */
    private var offeredAtMs: Long? = null

    /** The card stays until it is answered, wherever the video is. */
    private var waitsForAnswer = false
    private var cancelled = false
    private var over = false

    /** The user said yes to mobile data for the next episode. */
    private var mobileDataAgreed = false

    /** What was found to play the next episode from. */
    private sealed interface Found {
        class Ready(val request: PlayRequest) : Found

        /** [answered]: there is nothing. False: the addon could not say. */
        class Nothing(val answered: Boolean) : Found

        /** There is one, and nothing was fetched yet: see [NextUpCard.MobileData]. */
        class AsksFirst(val stream: StreamItem) : Found
        data object Offline : Found
    }

    // ------------------------------------------------------------------------------------
    // From the player
    // ------------------------------------------------------------------------------------

    /** [request] plays now. */
    fun start(request: PlayRequest) {
        stop()
        if (this.request?.metaId != request.metaId) {
            lastStream = null
            episodes = null
        }
        this.request = request
        request.stream?.let { lastStream = it }
        chapters = emptyList()
        next = null
        mobileDataAgreed = false
        heldBack = null
        positionMs = 0
        durationMs = 0
        offeredAtMs = null
        waitsForAnswer = false
        cancelled = false
        over = false
        _state.value = NextUpState()
        findNext()
        loadEpisodes()
    }

    /** The player closes. */
    fun stop() {
        loading?.cancel()
        search?.cancel()
        search = null
        switching?.cancel()
        busy = false
        keep(null)
    }

    /** What was found last. A link that is not needed any more is given back. */
    private fun keep(new: Found?) {
        val old = found
        found = new
        if (new !== warmed) cool()
        if (old is Found.Ready && old !== new) source.giveBack(old.request.url)
    }

    /** The server has nothing more to do for the episode that plays: it can begin with the next one. Once for each link. */
    private fun warm() {
        val found = found
        if (found !is Found.Ready || found === warmed || cancelled || isFile(found.request) || mustAskFirst(found) || clock() - foundAt >= WARM_GOOD_MS) return
        warmed = found
        player.warm(found.request)
    }

    private fun cool() {
        if (warmed == null) return
        warmed = null
        player.cool()
    }

    /** The chapters of the file, once they are known. */
    fun onChapters(chapters: List<Chapter>) {
        this.chapters = chapters
    }

    /** Where the video is; called about twice a second, and also while it is paused. [isLoaded]: from there to its end. */
    fun onPosition(positionMs: Long, durationMs: Long, speed: Float, isLoaded: Boolean = false) {
        if (request == null || over) return
        this.positionMs = positionMs
        this.durationMs = durationMs
        val timing = nextUpTiming(durationMs, creditsStart(chapters, durationMs)) ?: return
        // Away from the end by hand: somebody is there.
        if (_state.value.card == NextUpCard.StillThere && positionMs < timing.showAtMs) waitsForAnswer = false
        if (busy || waitsForAnswer) return
        if (positionMs >= timing.showAtMs - SEARCH_AHEAD_MS && !cancelled) prepare()
        // (Not beside a film that still needs its server: some allow one connection.)
        if (isLoaded) warm() else cool()
        val next = next
        if (positionMs < timing.showAtMs || cancelled || next == null || !isOffered(next)) {
            offeredAtMs = null
            show(null)
            return
        }
        val byItself = autoplay() && !next.skips
        if (byItself && watching.mustAsk) {
            ask(NextUpCard.StillThere)
            return
        }
        if (isMissing(found)) {
            show(NextUpCard.Choose)
            return
        }
        if (mustAskFirst(found)) {
            show(NextUpCard.MobileData)
            return
        }
        if (!byItself) {
            show(NextUpCard.Offer(null))
            return
        }
        // Into the credits only with the next episode at hand; else there is time until the end.
        val from = minOf(offeredAtMs ?: positionMs, positionMs)
        offeredAtMs = from
        val playAtMs = if (timing.playAtMs != null && found is Found.Ready) minOf(maxOf(timing.playAtMs, from + CREDITS_COUNTDOWN_MS), durationMs) else durationMs
        if (playAtMs < durationMs && positionMs >= playAtMs) switch(byHand = false) else show(NextUpCard.Offer(secondsLeft(positionMs, playAtMs, speed)))
    }

    /**
     * The video is over. True: the player stays open, the next episode comes or a question is
     * on screen. False: it closes, as after any other video.
     */
    fun onEnded(): Boolean {
        if (over) return true
        over = true
        if (busy || waitsForAnswer) return true
        val next = next ?: return false
        if (cancelled || !autoplay() || next.skips || !isOffered(next)) return false
        if (watching.mustAsk) ask(NextUpCard.StillThere) else switch(byHand = false)
        return true
    }

    /** The video that was over plays again, from the start or a place the user chose. */
    fun onReplay() {
        if (!over) return
        over = false
        waitsForAnswer = false
        if (!busy) show(null)
    }

    /** Whether the player is on screen. A switch under way waits until it is again. */
    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        if (!active) {
            leftAt = now()
            return
        }
        // [clock] stands still while the device sleeps, the time of day does not: what was found is that much older.
        foundAt -= (now() - leftAt).inWholeMilliseconds.coerceAtLeast(0)
        heldBack?.let { byHand ->
            heldBack = null
            switch(byHand)
        }
    }

    // ------------------------------------------------------------------------------------
    // From the user
    // ------------------------------------------------------------------------------------

    /** Anything was touched or pressed. */
    fun touched() = watching.touched()

    /**
     * The "Next episode" button, "Play now", "Try again", the "next" of a headset or a
     * notification. Pressed again while it works, or right after: once is enough.
     */
    fun next() {
        touched()
        findNext()
        val at = clock()
        if (request == null || next == null || busy || at - acceptedAt < PRESS_AGAIN_MS) return
        acceptedAt = at
        if (_state.value.card == NextUpCard.MobileData) mobileDataAgreed = true
        switch(byHand = true)
    }

    /** "Choose a stream": the streams list of the next episode. */
    fun choose() {
        touched()
        val next = next ?: return
        if (!busy) request?.let { player.chooseNext(it.following(next.video, url = ""), isNearEnd()) }
    }

    /** Another episode, from the list: its versions are shown. */
    fun chooseEpisode(video: Video) {
        touched()
        if (!busy) request?.let { player.chooseNext(it.following(video, url = ""), finished = false) }
    }

    /** "Keep watching" on the question whether anybody is there. */
    fun keepWatching() {
        touched()
        waitsForAnswer = false
        if (over) next() else show(null)
    }

    /** "Cancel". */
    fun cancel() {
        touched()
        switching?.cancel()
        busy = false
        heldBack = null
        waitsForAnswer = false
        if (over) {
            player.closePlayer()
            return
        }
        // Before the card's time only the button was pressed: the card still comes near the end.
        if (isNearEnd()) {
            cancelled = true
            cool()
        }
        show(null)
    }

    // ------------------------------------------------------------------------------------

    private fun show(card: NextUpCard?) {
        val state = _state.value
        if (state.card != card) _state.value = state.copy(card = card)
    }

    private fun ask(card: NextUpCard) {
        waitsForAnswer = true
        show(card)
    }

    private fun isNearEnd(): Boolean =
        over || nextUpTiming(durationMs, creditsStart(chapters, durationMs))?.let { positionMs >= it.showAtMs } == true

    /** It is known that there is nothing to go on with. */
    private fun isMissing(found: Found?) = found is Found.Nothing && found.answered

    /** The user has not said yes to mobile data, and it is needed now. */
    private fun mustAskFirst(found: Found?): Boolean {
        val stream = when (found) {
            is Found.AsksFirst -> found.stream
            is Found.Ready -> found.request.stream
            else -> null
        }
        return stream != null && !mobileDataAgreed && source.asksFirst(stream)
    }

    /** Whether the player speaks of [next] by itself. */
    private fun isOffered(next: NextEpisode): Boolean = when {
        // It may not be out: only with a stream for it.
        next.undated && found !is Found.Ready && found !is Found.AsksFirst -> false
        // Watching downloads with no connection, and this one is not downloaded.
        found == Found.Offline && isFile(request) -> false
        else -> true
    }

    private fun isFile(request: PlayRequest?) = request != null && isDownloadedFile(request.url)

    private fun loadEpisodes() {
        val request = request ?: return
        if (episodes?.complete == true || loading?.isActive == true) return
        loading = scope.launch {
            val list = orNull { source.episodes(request.kind, request.metaId) } ?: return@launch
            episodes = list
            findNext()
        }
    }

    private fun findNext() {
        val request = request ?: return
        val list = episodes ?: return
        if (busy) return
        val before = next
        val after = nextEpisode(list, request.kind, request.videoId, request.season, request.episode, now())
        next = after
        if (after?.video?.id != before?.video?.id) {
            search?.cancel()
            search = null
            keep(null)
            mobileDataAgreed = false
        }
        _state.value = _state.value.copy(
            episodes = if (request.season != null && list.complete) list.videos else emptyList(),
            next = after?.video?.let { NextUpEpisode(episodeCode(it.season, it.episode), it.title, it.thumbnail, request.poster) },
        )
    }

    /** Looks for the next episode's stream now, so that it is there when it is needed. */
    private fun prepare() {
        if (search?.isActive == true) return
        val age = clock() - foundAt
        when (val found = found) {
            null -> Unit
            is Found.Ready -> if (age < LINK_GOOD_MS) return
            is Found.Nothing -> if (age < (if (found.answered) LINK_GOOD_MS else SEARCH_AGAIN_MS)) return
            is Found.AsksFirst -> if (mustAskFirst(found)) return
            Found.Offline -> if (age < SEARCH_AGAIN_MS) return
        }
        // The list was not to be had at the start, or it was only that of the downloads.
        loadEpisodes()
        val next = next ?: return
        startSearch(next)
    }

    private fun startSearch(next: NextEpisode): Deferred<Found> {
        search?.cancel()
        val searching = scope.async {
            look(next).also {
                keep(it)
                foundAt = clock()
            }
        }
        search = searching
        return searching
    }

    /** What to play [next] from. Never fails. */
    private suspend fun look(next: NextEpisode): Found {
        val request = request ?: return Found.Nothing(answered = false)
        val video = next.video
        orNull { source.download(request.metaId, video.id) }?.let {
            source.prefetchSubtitles(request.kind, video.id, null)
            return Found.Ready(request.following(video, url = it))
        }
        if (!source.isOnline()) return Found.Offline
        // A stream that plays from a link of which nothing is known any more (the app was restarted).
        val current = lastStream
            ?: (if (isFile(request)) null else orNull { source.lastStream(request.metaId, request.videoId) })
        if (current?.bingeGroup.isNullOrBlank()) return Found.Nothing(answered = true)
        val streams = tried { source.streams(current.addonUrl, request.kind, request.metaId, video.id) }
            ?: return if (source.isOnline()) Found.Nothing(answered = false) else Found.Offline
        val stream = pickNextStream(streams, current) ?: return Found.Nothing(answered = true)
        if (!mobileDataAgreed && source.asksFirst(stream)) return Found.AsksFirst(stream)
        source.prefetchSubtitles(request.kind, video.id, stream)
        val link = tried { source.resolve(stream) }
            ?: return if (source.isOnline()) Found.Nothing(answered = false) else Found.Offline
        return Found.Ready(request.following(video, url = link.url, headers = link.headers, stream = stream))
    }

    /** [ask], again after a failure that can pass. */
    private suspend fun <T : Any> tried(ask: suspend () -> T): T? {
        var failures = 0
        while (true) {
            try {
                return ask()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CoreException.Network) {
                if (++failures >= MAX_TRIES) return null
                pause(TRY_AGAIN_MS)
            } catch (e: Exception) {
                return null
            }
        }
    }

    private suspend fun <T : Any> orNull(ask: suspend () -> T?): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Goes to the next episode. [byHand]: the user asked for it. */
    private fun switch(byHand: Boolean) {
        val next = next ?: return
        if (busy) return
        if (!active) {
            heldBack = byHand
            return
        }
        busy = true
        waitsForAnswer = false
        show(NextUpCard.Working)
        switching = scope.launch {
            val found = foundNow(next)
            busy = false
            // Left meanwhile: nothing may start behind the scenes.
            if (!active) {
                heldBack = byHand
                return@launch
            }
            val finished = isNearEnd()
            when {
                found is Found.Ready -> {
                    if (!byHand) watching.startedByItself()
                    // A press that comes a moment later was meant for this change.
                    acceptedAt = clock()
                    // It is the player's now.
                    if (this@NextUp.found === found) this@NextUp.found = null
                    if (warmed === found) warmed = null
                    player.playNext(found.request, finished)
                }
                found == Found.Offline -> ask(NextUpCard.Offline)
                found is Found.AsksFirst -> ask(NextUpCard.MobileData)
                !byHand && next.undated -> player.closePlayer()
                small -> ask(NextUpCard.Choose)
                else -> request?.let { player.chooseNext(it.following(next.video, url = ""), finished) }
            }
        }
    }

    private suspend fun foundNow(next: NextEpisode): Found {
        // The download can have been deleted since, or have finished.
        val file = request?.let { r -> orNull { source.download(r.metaId, next.video.id) } }
        if (file != null) return Found.Ready(request!!.following(next.video, url = file))
        val before = found
        // (Also when Wi-Fi has gone since a link was found.)
        if (mustAskFirst(before)) return before as? Found.AsksFirst ?: Found.AsksFirst((before as Found.Ready).request.stream!!)
        val good = when (before) {
            is Found.Ready -> !isFile(before.request) && clock() - foundAt < LINK_GOOD_MS
            is Found.Nothing -> before.answered && clock() - foundAt < LINK_GOOD_MS
            else -> false
        }
        if (good && before != null) return before
        val searching = search?.takeIf { it.isActive } ?: startSearch(next)
        return coroutineScope {
            val patience = launch { pause(PATIENCE_MS) }
            select {
                searching.onAwait { it }
                patience.onJoin { Found.Nothing(answered = false) }
            }.also { patience.cancel() }
        }
    }

    private companion object {
        /** The next stream is looked for this long before the card comes up. */
        const val SEARCH_AHEAD_MS = 90_000L

        /** A link older than this is asked for again: it can have expired. */
        const val LINK_GOOD_MS = 20 * 60_000L
        const val SEARCH_AGAIN_MS = 15_000L

        /** Only one much younger is asked for ahead: the server is to have it still when the episode is over. */
        const val WARM_GOOD_MS = 10 * 60_000L

        /** How long the user waits for a stream that is not there yet before they get the list. */
        const val PATIENCE_MS = 25_000L

        const val TRY_AGAIN_MS = 2_000L
        const val MAX_TRIES = 3

        /** Two presses closer together than this are one. */
        const val PRESS_AGAIN_MS = 1_500L
    }
}

/** The request for [video], of the same title as this one. */
fun PlayRequest.following(video: Video, url: String, headers: Map<String, String> = emptyMap(), stream: StreamItem? = null): PlayRequest {
    val code = episodeCode(video.season, video.episode)
    return copy(
        url = url, headers = headers, stream = stream, videoId = video.id, season = video.season, episode = video.episode,
        subtitle = if (code != null) "$code - ${video.title}" else video.title, orStreams = false,
    )
}
