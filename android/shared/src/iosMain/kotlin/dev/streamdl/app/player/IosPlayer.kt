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
import dev.streamdl.app.live.clockText
import dev.streamdl.app.platform.Awake
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Forward10
import dev.streamdl.app.ui.icons.GraphicEq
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
            Awake.watching(current === controller && controller.presentingViewController != null)
        }
    }

    /** Closes a player that is open (main thread). */
    fun close() {
        current?.let(::dismiss)
    }

    private fun dismiss(controller: UIViewController) {
        if (current === controller) current = null
        Awake.watching(false)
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

/** The device's languages as 2-letter codes ("en", "pl"). */
private fun deviceLanguages(): List<String> =
    NSLocale.preferredLanguages.mapNotNull { (it as? String)?.substringBefore('-')?.lowercase() }.distinct()

/** The iPhone around the player. */
private object IosHost : PlayerHost {
    override fun languages() = deviceLanguages()
    override fun downloadLanguages() = dev.streamdl.app.player.downloadLanguages()
    override fun fileExists(path: String) = NSFileManager.defaultManager.fileExistsAtPath(path)
    override fun onScreen() = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground
    override fun keepScreenOn(on: Boolean) = Awake.watching(on)

    override fun nowPlaying(request: PlayRequest, keys: PlayerKeys) = IosNowPlaying(request, keys)
}

/** The player, one episode after the other. */
@Composable
internal fun IosPlayerScreen(request: PlayRequest, engines: VideoEngineFactory, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val episodes = remember { PlayerEpisodes(request, { VlcPlayback(engines.create()) }, IosHost, scope, onClose) }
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
    key(episodes.session) { EpisodeScreen(episodes, light) }
}

/** One video (VLC's view) with Compose controls, menus and the error screen. */
@Composable
private fun EpisodeScreen(episodes: PlayerEpisodes, light: ScreenLight) {
    val session = remember { episodes.session }
    val nextUp = episodes.nextUp
    val skipIntro = episodes.skipIntro
    val ui = session.ui
    val engine = session.engine
    val request = session.request
    val next by nextUp.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        session.load(null)
        session.attachSubtitles()
    }
    LaunchedEffect(Unit) { session.followTorrent { false } }
    LaunchedEffect(Unit) {
        // The controls (title, time) stay 5 s after the player opens, then go while it plays.
        ui.lastTouch = dev.streamdl.app.platform.monotonicMillis()
        while (isActive) {
            delay(250)
            episodes.tick()
            val now = dev.streamdl.app.platform.monotonicMillis()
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
            if (!session.live.sound) {
                // iOS suspends the app soon after it leaves the screen: a background task gives the
                // PAUSED report the time to go out, and the downloads that waited for the film to start.
                val app = UIApplication.sharedApplication
                var task = UIBackgroundTaskInvalid
                val end: () -> Unit = {
                    if (task != UIBackgroundTaskInvalid) {
                        app.endBackgroundTask(task)
                        task = UIBackgroundTaskInvalid
                    }
                }
                task = app.beginBackgroundTaskWithName("streamdl.player.paused", expirationHandler = end)
                if (engine.isPlaying()) session.togglePlay()
                session.letDownloadsGoOn()
                PlaybackReports.afterSent { dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L), dispatch_get_main_queue()) { end() } }
            }
        }
        val back = NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> session.seenAgain() }
        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(observer)
            NSNotificationCenter.defaultCenter.removeObserver(back)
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
                factory = { (engine as VlcPlayback).view },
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
                PlayerProblem(
                    message = message,
                    canRetry = ui.canRetry && request.stream != null,
                    canOther = request.stream != null,
                    onRetry = { scope.launch { session.retry() } },
                    onOther = { session.otherStreams() },
                    onBack = { session.close() },
                )
            }
            // VLC takes a new size only when the video is opened again: once, after the last tap.
            var style by remember { mutableStateOf(session.prefs.subtitleStyle) }
            LaunchedEffect(style) {
                delay(900)
                // (Not cut off by the next tap.)
                scope.launch { session.setSubtitleStyle(style) }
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
private fun Controls(request: PlayRequest, ui: PlayerUi, session: PlaybackSession, onTouch: () -> Unit, onSeekTo: (Long) -> Unit, onNext: (() -> Unit)?) {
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
