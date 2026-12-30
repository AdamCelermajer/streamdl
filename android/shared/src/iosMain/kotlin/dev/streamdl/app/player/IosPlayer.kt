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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import dev.streamdl.app.live.clockText
import dev.streamdl.app.platform.Awake
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.GraphicEq
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.PlayArrow
import dev.streamdl.app.ui.icons.Replay10
import dev.streamdl.app.ui.icons.Settings
import dev.streamdl.app.ui.icons.SkipNext
import dev.streamdl.app.ui.icons.SmallWindow
import dev.streamdl.app.ui.icons.Subtitles
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.StreamDlTheme
import kotlin.math.abs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.Foundation.NSFileManager
import platform.Foundation.NSLocale
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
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
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/** Opens and closes the player: a Compose view controller presented over the app, and the small window. */
object IosPlayer {
    private var player: OpenPlayer? = null

    /** The view controller of [player], while it has one. */
    private var current: UIViewController? = null

    /** Players being dismissed (their animation runs); a new one is shown when they are gone. */
    private val dismissing = ArrayList<UIViewController>()
    private val waiting = ArrayList<() -> Unit>()

    fun present(request: PlayRequest, engines: VideoEngineFactory) {
        dispatch_async(dispatch_get_main_queue()) {
            player?.end()
            whenNoDismissal {
                val opened = OpenPlayer(request, engines, show = ::show, hide = ::hide, onEnd = ::ended)
                player = opened
                show(opened) {}
                // (Nothing to show it over.)
                if (current == null) opened.end()
            }
        }
    }

    /** [done]: it is on the screen. */
    private fun show(shown: OpenPlayer, done: () -> Unit) {
        whenNoDismissal {
            // The app's controller, or what it shows modally (a sheet); not a player going away.
            val host = topController()?.takeIf { !it.isBeingDismissed() && player === shown && current == null }
            if (host != null) {
                val controller = ComposeUIViewController { IosPlayerScreen(shown) }
                controller.modalPresentationStyle = UIModalPresentationFullScreen
                current = controller
                host.presentViewController(controller, animated = !shown.isSmall) {
                    // Only once it is on screen, and only if it was not closed meanwhile: a player that
                    // could not be shown never leaves the screen lock off.
                    Awake.watching(current === controller && controller.presentingViewController != null)
                    done()
                }
            } else {
                done()
            }
        }
    }

    /** Closes a player that lies over the app (main thread). */
    fun close() {
        if (current != null) player?.end()
    }

    private fun ended(player: OpenPlayer) {
        if (this.player !== player) return
        this.player = null
        Awake.watching(false)
        hide()
    }

    private fun hide() {
        val controller = current ?: return
        current = null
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

/** The brightness of the screen, as chosen in the player: the one from before is back when it closes or the app is left. */
internal class ScreenLight {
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

/** The device's languages as 2-letter codes ("en", "pl"). */
private fun deviceLanguages(): List<String> =
    NSLocale.preferredLanguages.mapNotNull { (it as? String)?.substringBefore('-')?.lowercase() }.distinct()

/** The iPhone around the player. */
private class IosHost(private val screen: VideoScreen, private val onKeys: (PlayerKeys) -> Unit) : PlayerHost {
    override fun languages() = deviceLanguages()
    override fun downloadLanguages() = dev.streamdl.app.player.downloadLanguages()
    override fun fileExists(path: String) = NSFileManager.defaultManager.fileExistsAtPath(path)
    override fun onScreen() =
        UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground || screen.isSmall() && !screen.isHidden()
    override fun keepScreenOn(on: Boolean) = Awake.watching(on)

    override fun nowPlaying(request: PlayRequest, keys: PlayerKeys): NowPlaying {
        onKeys(keys)
        val system = IosNowPlaying(request, keys)
        return object : NowPlaying {
            override fun show(now: NowPlayingState) {
                system.show(now)
                screen.show(now.playing, now.positionMs, now.durationMs, now.speed, now.live, now.sound)
            }

            override fun close() = system.close()
        }
    }
}

/**
 * One open player, one episode after the other. Its screen can go while the film plays on in the small window
 * ([PlayerPlace]), and iOS draws no screen of an app in the background: so what has to go on is here.
 * Main thread only.
 */
internal class OpenPlayer(
    request: PlayRequest,
    engines: VideoEngineFactory,
    private val show: (OpenPlayer, () -> Unit) -> Unit,
    private val hide: () -> Unit,
    private val onEnd: (OpenPlayer) -> Unit,
) {
    val scope = MainScope()
    val screen = engines.screen(small = Platform.current.run { asksForSmallWindow && PlayerPrefs(settings("player")).smallWindow })

    /** What the system's buttons do with the video of now. */
    private var keys: PlayerKeys? = null
    val episodes = PlayerEpisodes(request, { VlcPlayback(screen.engine()) }, IosHost(screen) { keys = it }, scope, ::end, ::begin)
    val isSmall get() = place.small

    /** The small window can be opened now. */
    var canBeSmall by mutableStateOf(false)
        private set
    private var ended = false
    private val observers = ArrayList<NSObjectProtocol>()

    private val place = PlayerPlace(object : PlayerPlace.Act {
        override fun hideScreen() = hide()
        override fun showScreen(done: () -> Unit) = show(this@OpenPlayer, done)
        override fun pause() = pauseUnseen()
        override fun makeFull() = screen.makeFull()
        override fun seenAgain() = episodes.session.seenAgain()
        override fun close() = finishing { episodes.session.close() }
    })

    init {
        screen.listen(object : SmallWindowEvents {
            override fun opened(asked: Boolean) {
                episodes.nextUp.small = true
                place.opened(asked, active = UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive)
            }

            override fun back(done: () -> Unit) = place.back(done)
            override fun closed(back: Boolean) {
                episodes.nextUp.small = false
                place.closed(back)
                // Nothing starts while the app is not on screen.
                if (!inFront()) episodes.nextUp.setActive(false)
            }

            override fun hidden(on: Boolean) = place.hidden(on)
            override fun play() {
                keys?.play()
            }

            override fun pause() {
                keys?.pause()
            }

            override fun seekBy(ms: Long) {
                keys?.seekBy(ms)
            }
        })
        observe(UIApplicationDidEnterBackgroundNotification) {
            val small = screen.isSmall()
            if (!small) episodes.nextUp.setActive(false)
            place.left(small)
        }
        observe(UIApplicationWillEnterForegroundNotification) {
            episodes.nextUp.setActive(true)
            place.returns()
        }
        observe(UIApplicationDidBecomeActiveNotification) { place.returned() }
        episodes.nextUp.start(request)
        begin(episodes.session)
        scope.launch {
            while (isActive) {
                delay(250)
                tick()
            }
        }
    }

    private fun inFront() = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground

    private fun observe(name: String?, action: () -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> action() }
    }

    private fun begin(session: PlaybackSession) {
        // The controls (title, time) stay 5 s after the player opens, then go while it plays.
        session.ui.lastTouch = dev.streamdl.app.platform.monotonicMillis()
        scope.launch {
            session.load(null)
            session.attachSubtitles()
        }
        scope.launch { session.followTorrent { false } }
    }

    private fun tick() {
        episodes.tick()
        if (ended) return
        val session = episodes.session
        val ui = session.ui
        canBeSmall = screen.canBeSmall()
        // The controls go away after 5 s without a touch while it plays.
        if (ui.controls && ui.playing && !session.live.sound && ui.menu == null && dev.streamdl.app.platform.monotonicMillis() - ui.lastTouch > 5_000) ui.controls = false
        if (ui.error != null || session.ended && episodes.nextUp.state.value.card != NextUpCard.Working) place.needsScreen()
    }

    /** Paused, with a report. (Not sound without a picture: radio goes on with the screen locked.) */
    private fun pauseUnseen() {
        val session = episodes.session
        if (ended || session.live.sound) return
        finishing {
            if (session.engine.isPlaying()) session.togglePlay()
            session.letDownloadsGoOn()
        }
    }

    /**
     * iOS suspends the app soon after it leaves the screen: a background task gives the report of [work] the
     * time to go out, and the downloads that waited for the film to start.
     */
    private fun finishing(work: () -> Unit) {
        val app = UIApplication.sharedApplication
        var task = UIBackgroundTaskInvalid
        val end: () -> Unit = {
            if (task != UIBackgroundTaskInvalid) {
                app.endBackgroundTask(task)
                task = UIBackgroundTaskInvalid
            }
        }
        task = app.beginBackgroundTaskWithName("streamdl.player.paused", expirationHandler = end)
        work()
        PlaybackReports.afterSent { dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L), dispatch_get_main_queue()) { end() } }
    }

    /** Closes it, with its screen and the small window. */
    fun end() {
        if (ended) return
        ended = true
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        observers.clear()
        episodes.nextUp.stop()
        // Also when it was closed from outside: the place is kept, and the lock screen lets go of it.
        episodes.session.leave(finished = false)
        screen.dispose()
        scope.cancel()
        onEnd(this)
    }
}

/** The player's screen. */
@Composable
internal fun IosPlayerScreen(player: OpenPlayer) {
    val light = remember { ScreenLight() }
    DisposableEffect(Unit) {
        val center = NSNotificationCenter.defaultCenter
        val observers = listOf(UIApplicationWillResignActiveNotification to false, UIApplicationDidBecomeActiveNotification to true).map { (name, active) ->
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> light.setActive(active) }
        }
        onDispose {
            observers.forEach(center::removeObserver)
            light.setActive(false)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        UIKitView(
            factory = { player.screen.view },
            modifier = Modifier.fillMaxSize(),
            properties = UIKitInteropProperties(interactionMode = null),
        )
        key(player.episodes.session) { EpisodeScreen(player, light) }
    }
}

/** The Compose controls, menus and the error screen over one video. */
@Composable
private fun EpisodeScreen(player: OpenPlayer, light: ScreenLight) {
    val episodes = player.episodes
    val session = remember { episodes.session }
    val nextUp = episodes.nextUp
    val skipIntro = episodes.skipIntro
    val ui = session.ui
    val request = session.request
    val next by nextUp.state.collectAsState()

    fun touched() {
        nextUp.touched()
        ui.lastTouch = dev.streamdl.app.platform.monotonicMillis()
    }

    StreamDlTheme {
        Box(Modifier.fillMaxSize()) {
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
            val loadingText = ui.loadingText
            if (loadingText != null && (ui.waiting || ui.buffering) && ui.error == null) {
                // Under the spinner, which is in the middle.
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.5f).padding(top = 48.dp, start = 32.dp, end = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ui.loadingProgress?.let { StartBar(it) }
                    Text(loadingText, color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
            }
            if (ui.controls && ui.error == null && !ui.over) {
                Controls(request, ui, session, onTouch = ::touched, onSeekTo = session::seekTo, onNext = if (next.next != null) nextUp::next else null, onSmall = if (player.canBeSmall) player.screen::makeSmall else null)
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
                PlayerProblem(
                    message = message,
                    canRetry = ui.canRetry && request.stream != null,
                    canOther = request.stream != null,
                    onRetry = { player.scope.launch { session.retry() } },
                    onOther = { session.otherStreams() },
                    onBack = { session.close() },
                )
            }
            // VLC takes a new size only when the video is opened again: once, after the last tap.
            var style by remember { mutableStateOf(session.prefs.subtitleStyle) }
            LaunchedEffect(style) {
                delay(900)
                // (Not cut off by the next tap.)
                player.scope.launch { session.setSubtitleStyle(style) }
            }
            ui.menu?.let { menu ->
                // Tracks are found, and loaded, a little at a time.
                LaunchedEffect(menu) {
                    while (true) {
                        delay(500)
                        if (!ui.waiting) ui.menuContent = session.menuContent(menu)
                    }
                }
                var delayMs by remember { mutableStateOf(session.subtitleDelayMs) }
                var soundMs by remember { mutableStateOf(session.soundDelayMs) }
                PlayerMenuPanel(
                    menu = menu,
                    content = ui.menuContent,
                    look = SubtitleLook(style, onStyle = { style = it }, background = false, delayMs, onDelay = {
                        delayMs = it
                        session.delaySubtitles(it)
                    }),
                    onSubtitle = {
                        session.chooseSubtitle(it)
                        ui.menuContent = session.menuContent(menu)
                    },
                    onAudio = session::chooseAudio,
                    onSpeed = session::chooseSpeed,
                    onDismiss = { ui.menu = null },
                    soundDelay = SoundDelay(soundMs) {
                        soundMs = it
                        session.delaySound(it)
                    },
                )
            }
        }
    }
}

@Composable
private fun Controls(request: PlayRequest, ui: PlayerUi, session: PlaybackSession, onTouch: () -> Unit, onSeekTo: (Long) -> Unit, onNext: (() -> Unit)?, onSmall: (() -> Unit)?) {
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
                ui.menuContent = session.menuContent(PlayerMenu.AUDIO)
                ui.menu = PlayerMenu.AUDIO
            }) { Icon(Icons.Rounded.GraphicEq, contentDescription = "Audio", tint = Color.White) }
            if (!session.live.live) IconButton(onClick = {
                onTouch()
                ui.menuContent = session.menuContent(PlayerMenu.SETTINGS)
                ui.menu = PlayerMenu.SETTINGS
            }) { Icon(Icons.Rounded.Settings, contentDescription = "Speed", tint = Color.White) }
            if (onSmall != null) IconButton(onClick = {
                onTouch()
                onSmall()
            }) { Icon(Icons.Rounded.SmallWindow, contentDescription = "Picture in picture", tint = Color.White) }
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
                if (session.live.live) LiveTag() else Text(clockText(shown), color = Color.White, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                if (duration > 0) Text(clockText(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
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
