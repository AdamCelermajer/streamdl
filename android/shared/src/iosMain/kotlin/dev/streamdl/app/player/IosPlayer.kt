@file:OptIn(ExperimentalForeignApi::class)

package dev.streamdl.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.ComposeUIViewController
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.appScope
import dev.streamdl.app.ui.common.twoDigits
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Replay10
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.SkipNext
import dev.streamdl.app.ui.icons.Subtitles
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.StreamDlTheme
import kotlin.math.abs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSLocale
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.preferredLanguages
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIModalPresentationFullScreen
import platform.UIKit.UIScreen
import platform.UIKit.UIViewController
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/** Opens and closes the full-screen player (a Compose view controller presented over the app). */
object IosPlayer {
    private var current: UIViewController? = null

    /** Players being dismissed (their animation runs); a new one is shown when they are gone. */
    private val dismissing = ArrayList<UIViewController>()
    private val waiting = ArrayList<() -> Unit>()

    fun present(request: PlayRequest, engines: VideoEngineFactory) {
        dispatch_async(dispatch_get_main_queue()) {
            close()
            whenNoDismissal { show(request, engines) }
        }
    }

    private fun show(request: PlayRequest, engines: VideoEngineFactory) {
        // The app's controller, or what it shows modally (a sheet); not a player going away.
        val host = topController()?.takeIf { !it.isBeingDismissed() } ?: return
        var controller: UIViewController? = null
        controller = ComposeUIViewController {
            IosPlayerScreen(request, engines, onClose = { controller?.let(::dismiss) })
        }
        controller.modalPresentationStyle = UIModalPresentationFullScreen
        current = controller
        host.presentViewController(controller, animated = true) {
            // Only once it is on screen, and only if it was not closed meanwhile: a player that
            // could not be shown never leaves the screen lock off.
            UIApplication.sharedApplication.idleTimerDisabled = current === controller && controller.presentingViewController != null
        }
    }

    /** Closes a player that is open (main thread). */
    fun close() {
        current?.let(::dismiss)
    }

    private fun dismiss(controller: UIViewController) {
        if (current === controller) current = null
        UIApplication.sharedApplication.idleTimerDisabled = false
        // Never shown, already gone, or already being dismissed: nothing to wait for.
        if (controller.presentingViewController == null || dismissing.any { it === controller }) return
        dismissing += controller
        controller.dismissViewControllerAnimated(true) { dismissed(controller) }
        // In case UIKit never calls back: a new player is not held up for ever.
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 2_000_000_000L), dispatch_get_main_queue()) { dismissed(controller) }
    }

    private fun dismissed(controller: UIViewController) {
        if (!dismissing.removeAll { it === controller } || dismissing.isNotEmpty()) return
        val run = waiting.toList()
        waiting.clear()
        run.forEach { it() }
    }

    private fun whenNoDismissal(block: () -> Unit) {
        if (dismissing.isEmpty()) block() else waiting += block
    }

    @Suppress("DEPRECATION")
    private fun topController(): UIViewController? {
        var top = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        while (true) top = top.presentedViewController ?: return top
    }
}

/**
 * The progress reports of the player, one after the other in the order they were made (as on
 * Android: sent each on its own they could overtake each other).
 */
private object ProgressReports {
    private class Queued(val report: ProgressReport?, val then: (() -> Unit)?)

    private val queue = Channel<Queued>(Channel.UNLIMITED)
    private var sending = false

    fun send(report: ProgressReport) = enqueue(Queued(report, null))

    /** [done] runs on the main thread once every report sent before it went out (or failed). */
    fun afterSent(done: () -> Unit) = enqueue(Queued(null, done))

    private fun enqueue(item: Queued) {
        if (!sending) {
            sending = true
            appScope.launch {
                for (next in queue) {
                    next.report?.let { report ->
                        try {
                            CoreProvider.await().reportProgress(report)
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                        }
                    }
                    next.then?.let { done -> dispatch_async(dispatch_get_main_queue()) { done() } }
                }
            }
        }
        queue.trySend(item)
    }
}

/** What the screen shows; the [Session] writes it on the main thread. */
private class PlayerUi {
    var waiting by mutableStateOf(true)

    var error by mutableStateOf<String?>(null)
    var canRetry by mutableStateOf(true)
    var controls by mutableStateOf(true)

    /** The video is over, and the next episode or a question about it comes: nothing to control. */
    var over by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var positionMs by mutableStateOf(0L)
    var durationMs by mutableStateOf(0L)
    var menu by mutableStateOf<PlayerMenu?>(null)
    var menuContent by mutableStateOf(PlayerMenuContent())

    var lastTouch by mutableStateOf(0L)

    /** What a finger that slides over the video changes right now. */
    var swipe by mutableStateOf<Swipe?>(null)
}

/** The brightness of the screen, as chosen in the player: the one from before is back when it closes or the app is left. */
private class ScreenLight {
    private var before: Double? = null
    private var chosen: Double? = null

    var level: Float
        get() = UIScreen.mainScreen.brightness.toFloat()
        set(value) {
            if (before == null) before = UIScreen.mainScreen.brightness
            chosen = value.toDouble()
            UIScreen.mainScreen.brightness = value.toDouble()
        }

    fun setActive(active: Boolean) {
        if (active) {
            chosen?.let { level = it.toFloat() }
        } else {
            before?.let { UIScreen.mainScreen.brightness = it }
            // (It can be set to something else meanwhile.)
            before = null
        }
    }
}

/**
 * The playback of one request: Android's PlayerActivity rules on a [VideoEngine]. [carried]: what
 * was chosen in the episode before; [follows]: that one played here just now. [onOver] is asked
 * at the end: true = the player stays open.
 */
private class Session(
    var request: PlayRequest,
    val engine: VideoEngine,
    val ui: PlayerUi,
    private val carried: PlayerChoices,
    private val follows: Boolean,
    private val onChapters: (List<Chapter>) -> Unit,
    val onOver: () -> Boolean,
    val onClose: () -> Unit,
) {
    val prefs = PlayerPrefs(Platform.current.settings("player"))
    var started = false
    var ended = false
    /** [close] ran: the player is going away. */
    var closed = false
    var failed = false
    var remembered = false
    var resumeChecked = false
    var resumedAtMs = 0L
    var lastPositionMs = 0L
    var lastDurationMs = 0L
    var speed = carried.speed
    /** Live, or without a picture: other rules (IosLive.kt). */
    val live = IosLive()
    private var nowPlaying: IosNowPlaying? = null

    /** Counts how often a video was opened here: subtitles that arrive late belong to one of them. */
    private var opening = 0
    val localFile get() = request.url.startsWith("/")

    /** Opens the video. Its subtitle files are added afterwards ([attachSubtitles]): it does not wait for them. */
    suspend fun load(startMs: Long?) {
        opening++
        subtitleChosen = false
        ui.error = null
        ui.waiting = true
        failed = false
        if (request.unresolved && !getLink()) return
        if (localFile && !NSFileManager.defaultManager.fileExistsAtPath(request.url)) {
            fail("This file is no longer on the device.", canRetry = false)
            return
        }
        // On their way while the saved position is read (most often they are there already).
        AddonSubtitles.prefetch(request.kind, request.videoId)
        val headers = sanitizeHeaders(request.headers)
        val unsupported = headers.filter { (k, _) -> !k.equals("user-agent", true) && !k.equals("referer", true) }
        if (unsupported.isNotEmpty()) {
            // VLC sends only a User-Agent and a Referer: a stream that needs more (a cookie, a
            // token header) would fail, or worse, play something else. Said plainly instead.
            fail("The iPhone player cannot open this stream.", canRetry = false)
            return
        }
        val resumeMs = startMs ?: runCatching {
            withContext(ioDispatcher) { CoreProvider.get().resumePosition(request.metaId, request.videoId) }
        }.getOrDefault(0L)
        resumedAtMs = resumeMs.coerceAtLeast(0)
        if (closed) return
        openLink(resumedAtMs)
        if (speed != 1f) engine.setRate(speed)
    }

    /** The player opened before there was a link ([opensAtOnce]). False: there is none, or the player was closed. */
    private suspend fun getLink(): Boolean {
        val stream = request.stream ?: return false
        try {
            val playable = CoreProvider.await().openStream(stream)
            request = request.copy(url = playable.url, headers = playable.headers)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            fail(if (!Platform.current.isOnline()) OFFLINE else t.userMessage())
            return false
        }
        return !closed
    }

    private fun openLink(startMs: Long) {
        val headers = sanitizeHeaders(request.headers)
        val url = if (localFile) NSURL.fileURLWithPath(request.url).absoluteString ?: request.url else request.url
        engine.open(
            url,
            headers.firstOrNull { it.first.equals("user-agent", true) }?.second,
            headers.firstOrNull { it.first.equals("referer", true) }?.second,
            startMs,
            (prefs.subtitleStyle.size.scale * 100).toInt(),
        )
    }

    /**
     * Adds the subtitle files of the video that [load] has just opened: those saved with a
     * download or sent with the stream at once, the addons' when they are there (VLC takes them
     * while it plays). One in the language chosen last is shown, unless the user has picked a track meanwhile.
     */
    suspend fun attachSubtitles() {
        val mine = opening
        fun gone() = closed || failed || ended || opening != mine
        if (gone()) return
        val saved = savedSubtitles()
        if (gone()) return
        val chosen = prefs.subtitleLanguage?.takeIf { it.isNotEmpty() }
        val savedFirst = saved.firstOrNull { chosen != null && languageCode(it.lang) == chosen }
        saved.forEach { track -> NSURL.fileURLWithPath(track.url).absoluteString?.let { engine.addSubtitle(it, track === savedFirst) } }
        // Those that came with the stream are there already.
        val own = request.stream?.subtitles.orEmpty()
        val ofStream = remoteSubtitles(own, perLanguage = MAX_FILES)
        val ownShown = savedFirst == null && !subtitleChosen && ofStream.any { it.second }
        ofStream.forEach { (link, select) -> engine.addSubtitle(link, select && ownShown) }
        val asked = AddonSubtitles.request(request.kind, request.videoId)?.await().orEmpty()
        if (gone()) return
        val known = own.map { it.url }.toSet()
        val undecided = savedFirst == null && !ownShown && !subtitleChosen
        remoteSubtitles(asked.filter { it.url !in known }, perLanguage = 2).forEach { (link, select) -> engine.addSubtitle(link, select && undecided) }
    }

    private val MAX_FILES = 12

    /** A line of the subtitle menu was tapped since the video was opened. */
    private var subtitleChosen = false

    /** The subtitle files saved with the download that is played. */
    private suspend fun savedSubtitles(): List<SubtitleTrack> {
        if (!localFile) return emptyList()
        return try {
            withContext(ioDispatcher) { CoreProvider.get().savedSubtitles(request.metaId, request.videoId) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            emptyList()
        }
    }

    /**
     * The links of subtitle files that came with the stream or from the subtitle addons, as on
     * Android: at most [perLanguage] in a language and [MAX_FILES] in all, the preferred languages
     * first; the first file in the language chosen last is to be shown at once.
     */
    private fun remoteSubtitles(tracks: List<SubtitleTrack>, perLanguage: Int): List<Pair<String, Boolean>> {
        val chosen = prefs.subtitleLanguage?.takeIf { it.isNotEmpty() }
        val preferred = listOfNotNull(chosen) + deviceLanguages() + "en"
        val counts = HashMap<String, Int>()
        val seen = HashSet<String>()
        val kept = tracks.filter { t ->
            val scheme = t.url.substringBefore(':').lowercase()
            if ((scheme != "http" && scheme != "https") || !seen.add(t.url)) return@filter false
            val lang = languageCode(t.lang)
            val n = counts[lang] ?: 0
            counts[lang] = n + 1
            n < perLanguage
        }.sortedBy { t -> preferred.indexOf(languageCode(t.lang)).let { if (it < 0) Int.MAX_VALUE else it } }.take(MAX_FILES)
        var selected = false
        return kept.map { t ->
            val select = !selected && chosen != null && languageCode(t.lang) == chosen
            if (select) selected = true
            t.url to select
        }
    }

    /** Called about 4 times a second on the main thread. */
    fun tick() {
        if (failed || ended || closed) return
        val state = engine.state()
        val position = engine.positionMs()
        val duration = engine.durationMs()
        if (duration > 0) lastDurationMs = duration
        if (position > 0) lastPositionMs = position
        ui.positionMs = lastPositionMs
        ui.durationMs = lastDurationMs
        val playing = engine.isPlaying()
        ui.playing = playing
        if (playing) live.playing(request, lastDurationMs, engine::hasPicture)
        // It got ready after the app was left: it does not play where nobody sees it.
        if (playing && ui.waiting && Kinds.isFilm(request.kind) && UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) engine.pause()
        if (live.sound && nowPlaying == null) nowPlaying = IosNowPlaying(request, live.live, onPlay = { if (!engine.isPlaying()) togglePlay() }, onPause = { if (engine.isPlaying()) togglePlay() })
        if (live.opensNow()) {
            engine.stop()
            openLink(0)
            return
        }
        // MobileVLCKit 3's state is the last event it saw: a video that plays often reads
        // "ES added" or "buffering", and the end of a file often reads "stopped", not "ended"
        // (seen on CI: the spinner stayed up over a playing video). So what the player does
        // counts too: playing is playing, and stopped at the end of a video that was playing is
        // its end. A "stopped" elsewhere (a video opened again) is left alone.
        stoppedTicks = if (state == EngineState.STOPPED && !playing) stoppedTicks + 1 else 0
        when (state) {
            EngineState.ENDED -> onEnded()
            EngineState.ERROR -> onError()
            EngineState.PAUSED -> ui.waiting = live.reconnecting
            EngineState.STOPPED -> if (started && (stoppedTicks >= 2 && atTheEnd() || stoppedTicks >= 8 && live.live)) onEnded()
            else -> if (state == EngineState.PLAYING || playing) onPlaying()
        }
        if (started && choosingTicks > 0) chooseAsBefore()
        if (started && chapterTicks > 0) lookForChapters()
    }

    /** VLC knows the chapters soon after it has opened the file: they are asked for during the first 5 s. */
    private var chapterTicks = 20

    private fun lookForChapters() {
        chapterTicks--
        val found = engine.chapters()
        if (found.isEmpty()) return
        chapterTicks = 0
        onChapters(found.map { Chapter(it.startMs, it.name) })
    }

    /** The tracks chosen by hand, in this episode or the one before: VLC knows them by their names only. */
    private var audio = carried.audio
    private var subtitle = carried.subtitle

    /** VLC finds the tracks one after the other: they are looked through for the first 3 s. */
    private var choosingTicks = if (follows || carried != PlayerChoices()) 12 else 0

    private fun chooseAsBefore() {
        choosingTicks--
        audio?.let { wanted ->
            val tracks = engine.audioTracks().filter { it.id >= 0 }
            val names = tracks.map { choiceOf(it) }
            // Another one in its language only when the very same one does not turn up.
            val at = sameTrack(wanted, names) ?: if (choosingTicks == 0) similarTrack(wanted, names) else null
            at?.let { tracks[it].id }?.takeIf { it != engine.currentAudio() }?.let(engine::selectAudio)
        }
        if (subtitleChosen) return
        if (prefs.subtitleLanguage == "") {
            // Turned off: not on again by a track the file shows by itself.
            if (follows && engine.currentSubtitle() >= 0) engine.selectSubtitle(-1)
            return
        }
        subtitle?.let { wanted ->
            val tracks = engine.subtitleTracks()
            val at = sameTrack(wanted, tracks.map { choiceOf(it) }) ?: return
            subtitleChosen = true
            engine.selectSubtitle(tracks[at].id)
        }
    }

    private fun choiceOf(track: EngineTrack) = TrackChoice(languageOfName(track.name), track.name)

    fun choices() = PlayerChoices(speed, audio, subtitle)

    private var stoppedTicks = 0

    private fun atTheEnd(): Boolean =
        lastDurationMs > 0 && lastPositionMs > 0 && lastPositionMs >= lastDurationMs - endTolerance(lastDurationMs)

    private fun onPlaying() {
        if (restartIfResumedAtTheEnd()) return
        ui.waiting = false
        if (!started) {
            started = true
            report(PlaybackEvent.STARTED)
        }
        // (Not what is live: without a length that takes a few seconds to know.)
        if (!remembered && !live.live && (lastDurationMs > 0 || live.decided)) {
            remembered = true
            request.stream?.let { stream ->
                appScope.launch(ioDispatcher) { runCatching { CoreProvider.get().rememberStream(stream) } }
            }
        }
    }

    /** The saved position is past the end of this file (another cut): start at the beginning. */
    private fun restartIfResumedAtTheEnd(): Boolean {
        if (resumeChecked || lastDurationMs <= 0) return false
        resumeChecked = true
        if (resumedAtMs <= 0 || resumedAtMs < lastDurationMs - endTolerance(lastDurationMs)) return false
        engine.seekTo(0)
        return true
    }

    private fun onEnded() {
        if (reopensLive()) return
        if (!started) {
            fail("This stream could not be played.")
            return
        }
        val reachedEnd = if (lastDurationMs > 0) {
            lastPositionMs > 0 && lastPositionMs >= lastDurationMs - endTolerance(lastDurationMs)
        } else {
            lastPositionMs >= 60_000
        }
        if (reachedEnd) {
            over()
        } else {
            fail("Playback stopped before the end.")
        }
    }

    private fun over() {
        ended = true
        report(PlaybackEvent.ENDED)
        ui.playing = false
        ui.menu = null
        ui.over = true
        // A question nobody answers does not keep the screen on.
        UIApplication.sharedApplication.idleTimerDisabled = false
        if (!onOver()) close(reportStop = false)
    }

    /** A live stream has no end: it broke off, and is opened anew for a while. True: dealt with. */
    private fun reopensLive(): Boolean {
        if (!live.live) return false
        if (live.brokeOff()) ui.waiting = live.reconnecting else fail(LIVE_LOST)
        return true
    }

    private fun onError() {
        if (reopensLive()) return
        if (started && failedAtTheEnd(lastPositionMs, lastDurationMs)) {
            over()
            return
        }
        fail(
            if (!Platform.current.isOnline() && !localFile) {
                OFFLINE
            } else if (started) {
                "Playback stopped: the server no longer answers."
            } else {
                "This stream could not be played."
            },
        )
    }

    fun fail(message: String, canRetry: Boolean = !localFile) {
        if (failed) return
        failed = true
        if (started) report(PlaybackEvent.STOPPED)
        engine.pause()
        nowPlaying?.show(playing = false)
        ui.waiting = false
        ui.canRetry = canRetry
        ui.error = message
    }

    /** "Try again": a fresh link for the stream (the old one can have expired), from where it stopped. */
    suspend fun retry() {
        live.reset()
        val startMs = lastPositionMs.takeIf { started && it > 0 }
        ui.error = null
        ui.waiting = true
        val stream = request.stream
        if (stream != null) {
            try {
                val fresh = withContext(ioDispatcher) { CoreProvider.get().freshStream(stream) }
                val playable = CoreProvider.get().openStream(fresh)
                if (closed) return
                request = request.copy(url = playable.url, headers = playable.headers, stream = fresh)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                ui.waiting = false
                ui.error = when {
                    !Platform.current.isOnline() -> OFFLINE
                    t is CoreException -> t.userMessage()
                    else -> "The stream could not be opened again."
                }
                return
            }
        }
        engine.stop()
        started = startMs != null
        resumeChecked = startMs != null
        load(startMs)
        attachSubtitles()
    }

    fun togglePlay() {
        if (engine.isPlaying()) {
            engine.pause()
            live.paused()
            nowPlaying?.show(playing = false)
            if (started) report(PlaybackEvent.PAUSED)
        } else {
            nowPlaying?.show(playing = true)
            if (live.resumesAnew()) ui.waiting = true else engine.play()
        }
    }

    /** The place counts at once, also while it is paused: closing now keeps it. */
    fun seekTo(ms: Long) {
        val target = ms.coerceAtLeast(0)
        engine.seekTo(target)
        lastPositionMs = target
        ui.positionMs = target
    }

    fun seekBy(deltaMs: Long) {
        val target = (engine.positionMs() + deltaMs).coerceAtLeast(0)
        seekTo(if (lastDurationMs > 0) target.coerceAtMost(lastDurationMs - 1000) else target)
    }

    fun menuContent(menu: PlayerMenu): PlayerMenuContent = when (menu) {
        PlayerMenu.SUBTITLES -> {
            val current = engine.currentSubtitle()
            PlayerMenuContent(
                subtitles = listOf(MenuChoice(-1, "Off", null, current < 0)) +
                    engine.subtitleTracks().map { MenuChoice(it.id, it.name, null, it.id == current) },
            )
        }
        PlayerMenu.SETTINGS -> {
            val current = engine.currentAudio()
            PlayerMenuContent(
                audio = engine.audioTracks().filter { it.id >= 0 }.map { MenuChoice(it.id, it.name, null, it.id == current) },
                speeds = SPEEDS,
                speed = speed,
            )
        }
    }

    fun chooseAudio(id: Int) {
        choosingTicks = 0
        engine.selectAudio(id)
        audio = engine.audioTracks().firstOrNull { it.id == id }?.let(::choiceOf)
    }

    fun chooseSubtitle(id: Int) {
        subtitleChosen = true
        engine.selectSubtitle(id)
        // An addon's file is just "Track 3" to VLC: that says nothing about the next episode.
        subtitle = engine.subtitleTracks().firstOrNull { it.id == id }?.let(::choiceOf)?.takeIf { it.language != null }
        if (id < 0) {
            prefs.subtitleLanguage = ""
        } else {
            // VLC names a track "English" or "Track 2 - [English]": the language is remembered
            // when the name says it.
            val name = engine.subtitleTracks().firstOrNull { it.id == id }?.name.orEmpty()
            languageOfName(name)?.let { prefs.subtitleLanguage = it }
        }
    }

    fun chooseSpeed(value: Float) {
        speed = value
        engine.setRate(value)
    }

    /** A new subtitle size: VLC takes it when the video is opened, so it is opened again here. */
    suspend fun setSubtitleSize(size: SubtitleSize) {
        if (size == prefs.subtitleStyle.size) return
        prefs.subtitleStyle = prefs.subtitleStyle.copy(size = size)
        if (failed || !started) return
        val at = engine.positionMs()
        val wasPlaying = engine.isPlaying()
        engine.stop()
        resumeChecked = true
        load(at)
        if (!wasPlaying) engine.pause()
        attachSubtitles()
    }

    fun report(event: PlaybackEvent) {
        val r = request
        if (lastDurationMs <= 0) return // nothing known yet: a saved position is not overwritten with 0
        ProgressReports.send(
            ProgressReport(
                kind = r.kind,
                metaId = r.metaId,
                videoId = r.videoId,
                name = r.title,
                poster = r.poster,
                season = r.season,
                episode = r.episode,
                positionMs = if (event == PlaybackEvent.ENDED) lastDurationMs else lastPositionMs.coerceIn(0, lastDurationMs),
                durationMs = lastDurationMs,
                event = event,
            ),
        )
    }

    fun close(reportStop: Boolean = true) {
        if (closed) return
        closed = true
        nowPlaying?.close()
        if (reportStop && started && !ended && !failed) report(PlaybackEvent.STOPPED)
        engine.dispose()
        onClose()
    }

    /** The next episode takes over: as [close], but the player stays. [finished]: near enough to the end to be watched. */
    fun leave(finished: Boolean) {
        if (closed) return
        closed = true
        nowPlaying?.close()
        if (started && !ended && !failed) report(if (finished) PlaybackEvent.ENDED else PlaybackEvent.STOPPED)
        engine.dispose()
    }

    fun otherStreams() {
        PlayerLauncher.requestOtherStreams(request)
        close()
    }

    companion object {
        const val OFFLINE = "You are offline."
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}

/** The device's languages as 2-letter codes ("en", "pl"). */
private fun deviceLanguages(): List<String> =
    NSLocale.preferredLanguages.mapNotNull { (it as? String)?.substringBefore('-')?.lowercase() }.distinct()

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "$h:${twoDigits((m).toInt())}:${twoDigits((s % 60).toInt())}" else "$m:${twoDigits((s % 60).toInt())}"
}

/**
 * What plays in one open player: an episode and those after it ([NextUp] says which and when).
 * Each has an engine of its own: VLC says "ended" of the last video until the next one plays.
 */
private class Episodes(request: PlayRequest, private val engines: VideoEngineFactory, scope: CoroutineScope, private val onClose: () -> Unit) : NextUpPlayer {
    val nextUp: NextUp = NextUp(scope, CoreNextUpSource, this, autoplay = { session.prefs.autoplayNext })
    val skipIntro = SkipIntro()
    var session by mutableStateOf(open(request, CarriedChoices.of(request.metaId, request.videoId), follows = false))
        private set

    private fun open(request: PlayRequest, choices: PlayerChoices, follows: Boolean) =
        Session(request, engines.create(), PlayerUi(), choices, follows, ::onChapters, onOver = { nextUp.onEnded() }, onClose = ::closed)

    private fun onChapters(chapters: List<Chapter>) {
        nextUp.onChapters(chapters)
        skipIntro.onChapters(chapters)
    }

    private fun closed() {
        nextUp.stop()
        onClose()
    }

    override fun playNext(request: PlayRequest, finished: Boolean) {
        val before = session
        if (before.closed) return
        before.leave(finished)
        UIApplication.sharedApplication.idleTimerDisabled = true
        skipIntro.reset()
        session = open(request, before.choices(), follows = true)
        nextUp.start(request)
    }

    override fun chooseNext(request: PlayRequest, finished: Boolean) {
        val before = session
        if (before.closed) return
        before.leave(finished)
        CarriedChoices.keepFor(request.metaId, request.videoId, before.choices())
        PlayerLauncher.requestOtherStreams(request)
        closed()
    }

    override fun closePlayer() = session.close()
}

/** The player, one episode after the other. */
@Composable
internal fun IosPlayerScreen(request: PlayRequest, engines: VideoEngineFactory, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val episodes = remember { Episodes(request, engines, scope, onClose) }
    val light = remember { ScreenLight() }
    DisposableEffect(Unit) {
        val nextUp = episodes.nextUp
        nextUp.start(request)
        // Nothing starts while the app is not on screen.
        val center = NSNotificationCenter.defaultCenter
        val observers = listOf(UIApplicationDidEnterBackgroundNotification to false, UIApplicationWillEnterForegroundNotification to true).map { (name, active) ->
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> nextUp.setActive(active) }
        } + listOf(UIApplicationWillResignActiveNotification to false, UIApplicationDidBecomeActiveNotification to true).map { (name, active) ->
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> light.setActive(active) }
        }
        onDispose {
            observers.forEach(center::removeObserver)
            nextUp.stop()
            light.setActive(false)
        }
    }
    key(episodes.session) { EpisodeScreen(episodes.session, episodes.nextUp, episodes.skipIntro, light) }
}

/** One video (VLC's view) with Compose controls, menus and the error screen. */
@Composable
private fun EpisodeScreen(session: Session, nextUp: NextUp, skipIntro: SkipIntro, light: ScreenLight) {
    val ui = session.ui
    val engine = session.engine
    val request = session.request
    val next by nextUp.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        session.load(null)
        session.attachSubtitles()
    }
    LaunchedEffect(Unit) {
        var lastProgress = 0L
        // The controls (title, time) stay 5 s after the player opens, then go while it plays.
        ui.lastTouch = dev.streamdl.app.platform.monotonicMillis()
        while (isActive) {
            delay(250)
            session.tick()
            if (session.started && !session.failed && !session.ended && !session.closed) {
                if (!session.live.live) skipIntro.onPosition(session.lastPositionMs, session.lastDurationMs)
                nextUp.onPosition(session.lastPositionMs, session.lastDurationMs, session.speed)
            }
            val now = dev.streamdl.app.platform.monotonicMillis()
            if (session.started && !session.failed && !session.ended && !session.closed && engine.isPlaying() && now - lastProgress >= 10_000) {
                lastProgress = now
                session.report(PlaybackEvent.PROGRESS)
            }
            // The controls go away after 5 s without a touch while it plays.
            if (ui.controls && ui.playing && !session.live.sound && ui.menu == null && now - ui.lastTouch > 5_000) ui.controls = false
        }
    }
    DisposableEffect(Unit) {
        // To the background: paused (VLC cannot play on without a view), with a report.
        val observer = NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue,
        ) { _ ->
            // (Not sound without a picture: radio goes on with the screen locked.)
            if (engine.isPlaying() && !session.live.sound) {
                // iOS suspends the app soon after it leaves the screen: a background task gives the
                // PAUSED report the time to go out.
                val app = UIApplication.sharedApplication
                var task = UIBackgroundTaskInvalid
                val end: () -> Unit = {
                    if (task != UIBackgroundTaskInvalid) {
                        app.endBackgroundTask(task)
                        task = UIBackgroundTaskInvalid
                    }
                }
                task = app.beginBackgroundTaskWithName("streamdl.player.paused", expirationHandler = end)
                session.togglePlay()
                ProgressReports.afterSent(end)
            }
        }
        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
            // Also when it was closed from outside: the place is kept, and the lock screen lets go of it.
            session.leave(finished = false)
        }
    }

    fun touched() {
        nextUp.touched()
        ui.lastTouch = dev.streamdl.app.platform.monotonicMillis()
    }

    StreamDlTheme {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            UIKitView(
                factory = { engine.view },
                modifier = Modifier.fillMaxSize(),
                properties = UIKitInteropProperties(interactionMode = null),
            )
            // Taps on the video show or hide the controls. A finger that slides changes the time or the
            // brightness (an app cannot set the volume of an iPhone).
            Box(
                Modifier.fillMaxSize().pointerInput(session) {
                    var swipe: PlayerSwipe? = null
                    var moved = Offset.Zero
                    fun end() {
                        swipe = null
                        ui.swipe = null
                    }
                    detectDragGestures(
                        onDragStart = { at ->
                            val seeks = session.started && !session.live.live && !session.live.sound
                            moved = Offset.Zero
                            swipe = if (session.failed || session.ended) null else PlayerSwipe(
                                at.x, at.y, size.width.toFloat(), size.height.toFloat(), density,
                                SwipeStart(session.lastPositionMs, if (seeks) session.lastDurationMs else 0, light.level, volume = null),
                            )
                        },
                        onDragCancel = ::end,
                        onDragEnd = {
                            val seek = ui.swipe as? Swipe.Seek
                            end()
                            if (seek != null && abs(seek.byMs) >= MIN_SEEK_MS && !session.failed && !session.ended) {
                                touched()
                                session.seekTo(seek.toMs.coerceAtMost(seek.durationMs - 1000))
                            }
                        },
                    ) { change, by ->
                        change.consume()
                        moved += by
                        val now = swipe?.move(moved.x, moved.y)
                        if (now is Swipe.Brightness) light.level = now.level
                        ui.swipe = now
                    }
                }.clickable(remember { MutableInteractionSource() }, indication = null) {
                    ui.controls = !ui.controls
                    touched()
                },
            )
            if (session.live.sound && ui.error == null) SoundLogo(request)
            if (ui.waiting && ui.error == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Palette.Amber)
                if (session.live.reconnecting) ReconnectingText()
                else if (request.stream != null && !session.localFile) OthersAfterAWhile { session.otherStreams() }
            }
            if (ui.controls && ui.error == null && !ui.over) {
                Controls(request, ui, session, onTouch = ::touched, onSeekTo = session::seekTo, onNext = if (next.next != null) nextUp::next else null)
            }
            if (ui.error == null) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    SwipeHint(ui.swipe, Modifier.align(Alignment.TopCenter).padding(top = 72.dp))
                    if (!ui.waiting && !ui.over) {
                        SkipIntroLayer(skipIntro, ui.controls, onSeekTo = {
                            touched()
                            session.seekTo(it)
                        })
                    }
                    NextUpLayer(next, nextUp, small = false)
                }
            }
            ui.error?.let { message ->
                ErrorPanel(
                    message = message,
                    canRetry = ui.canRetry && request.stream != null,
                    canOther = request.stream != null,
                    onRetry = { scope.launch { session.retry() } },
                    onOther = { session.otherStreams() },
                    onBack = { session.close() },
                )
            }
            ui.menu?.let { menu ->
                PlayerMenuPanel(
                    menu = menu,
                    content = ui.menuContent,
                    onSubtitle = {
                        session.chooseSubtitle(it)
                        ui.menu = null
                    },
                    onAudio = {
                        session.chooseAudio(it)
                        ui.menu = null
                    },
                    onSpeed = {
                        session.chooseSpeed(it)
                        ui.menu = null
                    },
                    onDismiss = { ui.menu = null },
                    // The subtitle size is in the subtitle menu, as on Android. VLC takes a new
                    // size when the video is opened again, so a choice closes the menu; VLC draws
                    // no box behind the text here (no background switch).
                    subtitleStyle = session.prefs.subtitleStyle,
                    onSubtitleStyle = { style ->
                        ui.menu = null
                        scope.launch { session.setSubtitleSize(style.size) }
                    },
                    styleBackground = false,
                )
            }
        }
    }
}

@Composable
private fun Controls(request: PlayRequest, ui: PlayerUi, session: Session, onTouch: () -> Unit, onSeekTo: (Long) -> Unit, onNext: (() -> Unit)?) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { session.close() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Column(Modifier.weight(1f)) {
                Text(request.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                request.subtitle?.let { Text(it, color = Palette.TextDim, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
            }
            // An icon as its neighbours: upright, a phone has no room for the words in large text.
            if (onNext != null) {
                IconButton(onClick = {
                    onTouch()
                    onNext()
                }) { Icon(Icons.Rounded.SkipNext, contentDescription = "Next episode", tint = Color.White) }
            }
            IconButton(onClick = {
                onTouch()
                ui.menuContent = session.menuContent(PlayerMenu.SUBTITLES)
                ui.menu = PlayerMenu.SUBTITLES
            }) { Icon(Icons.Rounded.Subtitles, contentDescription = "Subtitles", tint = Color.White) }
            IconButton(onClick = {
                onTouch()
                ui.menuContent = session.menuContent(PlayerMenu.SETTINGS)
                ui.menu = PlayerMenu.SETTINGS
            }) { Icon(Icons.Rounded.Settings, contentDescription = "Audio and speed", tint = Color.White) }
        }
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!session.live.live) SkipButton(Icons.Rounded.Replay10, "Back 10 seconds") {
                onTouch()
                session.seekBy(-10_000)
            }
            IconButton(onClick = {
                onTouch()
                session.togglePlay()
            }, modifier = Modifier.size(72.dp)) {
                Icon(
                    if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (ui.playing) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(56.dp),
                )
            }
            if (!session.live.live) SkipButton(Icons.Rounded.Forward10, "Forward 10 seconds") {
                onTouch()
                session.seekBy(10_000)
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val duration = ui.durationMs
            if (duration > 0) {
                Slider(
                    value = dragging ?: (ui.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                    onValueChange = {
                        onTouch()
                        dragging = it
                    },
                    onValueChangeFinished = {
                        dragging?.let { onSeekTo((it * duration).toLong()) }
                        dragging = null
                    },
                    colors = SliderDefaults.colors(thumbColor = Palette.Amber, activeTrackColor = Palette.Amber),
                )
            }
            Row(Modifier.fillMaxWidth()) {
                val shown = dragging?.let { (it * duration).toLong() } ?: ui.positionMs
                if (session.live.live) LiveTag() else Text(clock(shown), color = Color.White, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                if (duration > 0) Text(clock(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun SkipButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(44.dp))
    }
}

@Composable
private fun ErrorPanel(message: String, canRetry: Boolean, canOther: Boolean, onRetry: () -> Unit, onOther: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
        }
        Column(
            Modifier.align(Alignment.Center).padding(24.dp).width(420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // A long text in a large size scrolls: the buttons stay on the screen.
            Text(
                message, color = Palette.Text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (canRetry) Button(onClick = onRetry) { Text("Try again") }
                if (canOther) OutlinedButton(onClick = onOther) { Text("Other streams") }
                if (!canRetry && !canOther) Button(onClick = onBack) { Text("Back") }
            }
        }
    }
}
