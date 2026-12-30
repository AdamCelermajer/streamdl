package dev.streamdl.app.player

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clip
import androidx.core.os.BundleCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import dev.streamdl.app.R
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.PlayableStream
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.data.Connectivity
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveSigns
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.continuesAsSound
import dev.streamdl.app.platform.HomeNetwork
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.tvScreen
import dev.streamdl.app.platform.SharedPrefsStore
import dev.streamdl.app.platform.fileAddress
import dev.streamdl.app.platform.isDownloadedFile
import dev.streamdl.app.platform.isFileThere
import dev.streamdl.app.torrents.StartProgress
import dev.streamdl.app.torrents.Torrents
import dev.streamdl.app.torrents.askTorrentStatus
import dev.streamdl.app.torrents.isTorrentAddress
import dev.streamdl.app.torrents.releaseTorrent
import dev.streamdl.app.torrents.torrentErrorMessage
import dev.streamdl.app.torrents.torrentStatusText
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.tv.Scene
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The way of the progress reports to the core: one after the other, in the order the players
 * made them. Sent each on its own they could overtake each other (PAUSED, then STOPPED on Back;
 * the 10 s PROGRESS just before ENDED), and the older position would be the one that is kept.
 * One queue for the whole process: with "Try again" a new player starts while the old one
 * sends its last report. Not an activity's scope: that report is sent while the activity goes away.
 */
internal object ProgressReports {
    private val queue = Channel<ProgressReport>(Channel.UNLIMITED)
    private val sending = AtomicBoolean(false)

    fun send(app: Context, report: ProgressReport) {
        if (sending.compareAndSet(false, true)) {
            AppStartup.appScope.launch {
                for (next in queue) {
                    try {
                        CoreProvider.await().reportProgress(next)
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        // The next ones are still sent.
                        Log.w("StreamDL", "player: progress report failed (${t.javaClass.simpleName})")
                    }
                }
            }
        }
        queue.trySend(report)
    }
}

/** What the screen around the video shows. Only written on the main thread. */
internal class PlayerUiState {
    var title by mutableStateOf("")
    var subtitle by mutableStateOf<String?>(null)

    /**
     * Nothing to see yet: the saved position or a fresh link is fetched, or the player opens the
     * video and fills its buffer. A spinner and the title bar (with Back) are shown; the
     * controller is not, it would show "Pause" and a length of 00:00 meanwhile.
     */
    var waiting by mutableStateOf(true)

    /**
     * A channel shows its first picture already, while it is still [waiting]: it gathers as much as it needs to play on, and
     * that comes no faster than it is broadcast. On a television the curtain goes up then.
     */
    var pictured by mutableStateOf(false)

    /** The video has stopped to load more, for long enough that the view shows its own spinner. */
    var buffering by mutableStateOf(false)

    /** Under either spinner: "Connected to 12 people, 2.4 MB/s". */
    var loadingText by mutableStateOf<String?>(null)

    /** The bar with it while [waiting]: how near the first picture is. Null: no bar. */
    var loadingProgress by mutableStateOf<Float?>(null)

    /**
     * The player's own controls are on screen. False until the video is ready: the controller
     * is not used before that (the title bar shows alone, with [waiting]).
     */
    var controlsVisible by mutableStateOf(false)

    /**
     * How opaque the controller is right now, 0..1, read every frame from its scrim while it
     * fades in or out: the title bar takes the same value, so the two show and hide as one.
     */
    var controlsAlpha by mutableFloatStateOf(0f)
    var subtitleStyle by mutableStateOf(SubtitleStyle())

    /** Of this video: another one has files of its own. (Read by the player's own thread.) */
    @Volatile
    var subtitleDelay = 0
        private set
    var subtitleDelayMs by mutableIntStateOf(0)
        private set
    var subtitleHeight by mutableIntStateOf(0)

    fun delaySubtitles(ms: Int) {
        subtitleDelay = ms
        subtitleDelayMs = ms
    }

    /** Of what the sound goes to ([SoundOutput]). (Read by the player's own thread, as well.) */
    @Volatile
    var soundDelay = 0
        private set
    var soundDelayMs by mutableIntStateOf(0)
        private set

    fun delaySound(ms: Int) {
        soundDelay = ms
        soundDelayMs = ms
    }
    var error by mutableStateOf<String?>(null)

    /** With [error]: "Try again" and "Other streams" make sense (a stream, not a downloaded file). */
    var canRetry by mutableStateOf(false)

    /** "Open in another app", if that is offered for what plays. */
    var otherPlayer by mutableStateOf<String?>(null)
    var inPip by mutableStateOf(false)

    /** The player's own subtitle or settings menu, if one is open, and what it lists. */
    var menu by mutableStateOf<PlayerMenu?>(null)
    var menuContent by mutableStateOf(PlayerMenuContent())

    /** So many pixels it covers from below. */
    var menuCovers = 0

    /** What a finger that slides over the video changes right now. */
    var swipe by mutableStateOf<Swipe?>(null)

    /** It is live ([LiveKeeper]); [behindLive]: far enough from the broadcast for "Go live". */
    var live by mutableStateOf(false)
    var behindLive by mutableStateOf(false)

    /** There is no seek bar: a broadcast that cannot be wound back. */
    var unseekable by mutableStateOf(false)

    /** A live stream broke off and is opened anew. */
    var reconnecting by mutableStateOf(false)

    /** What the controls on a television show. */
    val film = TvFilm()
}

/**
 * The full-screen player: AndroidX Media3's ExoPlayer, shown with Media3's own [PlayerView] and
 * its controller (seek bar, play/pause, 10 s back/forward, subtitle menu, and a settings menu
 * with audio track and playback speed). Started through [PlayerLauncher.play].
 *
 * Reports progress to the core as the contract asks: STARTED when playback begins, PROGRESS
 * about every 10 s while playing, PAUSED on pause, STOPPED when it is closed (or left) before
 * the end, ENDED at the end.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val ui = PlayerUiState()
    private val main = Handler(Looper.getMainLooper())

    private var request: PlayRequest? = null
    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var session: MediaSession? = null
    private var sessionPlayer: SessionPlayer? = null
    private var prefs: PlayerPrefs? = null

    /** Puts the screen of a television into the rate of the film; what plays has to wait while it does ([screenChanges]). */
    private var screen: ScreenRate? = null
    private var waitsForScreen = false // it was playing, and does again when the screen is there
    private var autoShows = true       // what [PlayerView.getControllerAutoShow] was before that
    private var screenAtMs = 0L        // when the screen was there last
    private var soundRetried = false   // the sound had failed while the screen changed

    /** The sound is decoded here, not passed on: the setting, or it failed once ([retryDecoded]). Then for the episodes that follow, too. */
    @Volatile private var decodesSound = false

    /** The next episode: which one, when and from what. This activity only does what it says ([nextUpPlayer]). */
    private val filmWatch by lazy { FilmWatch(lifecycleScope) }
    private val nextUp by lazy { NextUp(lifecycleScope, CoreNextUpSource, nextUpPlayer, autoplay = { prefs?.autoplayNext != false }) }
    private val skipIntro = SkipIntro()

    /** What was chosen here or in the episode before. */
    private var choices = PlayerChoices()
    private var choicesMade = false   // [choices] were made in the tracks of this video
    private var loading: Job? = null  // the video is being opened

    /** The addresses of the subtitle files that were added to the video (read by loader threads). */
    private val subtitleLinks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The subtitle files saved with the download that is played. */
    private var savedSubtitles: List<SubtitleTrack> = emptyList()

    /** The subtitle files the video was opened with. */
    private var subtitleFiles: List<MediaItem.SubtitleConfiguration> = emptyList()

    /**
     * Subtitle files the addons sent after the video was opened. Media3 takes subtitle files
     * only with the video: they are in the subtitle menu, and the video is opened again with
     * them when one is chosen, or at once if they bring what the user wants ([takeLateSubtitles]).
     */
    private var lateSubtitles: List<MediaItem.SubtitleConfiguration> = emptyList()

    /** What to choose once the video is open again with [lateSubtitles]; null: nothing. */
    private var afterReopening: Reopened? = null

    /**
     * The device decoders that started on this video and then failed (read by the player's
     * threads). They are not offered to it again: see [retryWithAnotherDecoder].
     */
    private val failedDecoders: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Left out for this video, and the video has not played with another decoder yet. */
    private val blamedDecoders = ArrayList<String>()
    private var decoderRetries = 0
    private var hiccups = 0            // how often a decoder that had played well was started again
    private var hiccupAtMs: Long? = null
    private var openedAtMs = 0L       // when the player was told to open the video
    private var waitsSinceMs = 0L     // it plays no more since then, because nothing is loaded (0: it does)
    private var hasJumped = false     // to somewhere else in the video, since it played last
    private var resumesAt: Deferred<Long>? = null // the saved position, asked for early ([askAhead])
    private var resumedAtMs = 0L      // the saved position the video was opened at
    private var resumeChecked = false // [resumedAtMs] was compared with the length of the video

    private var foreground = false    // between onStart and onStop: the only time anything may play or load
    private var pendingPrepare = false // the video is to be opened as soon as the player is seen again
    private var wasLetGo = false      // [letGo], and it is not ready again yet
    private var loaded = false        // the video was ready to play at least once
    private var started = false       // STARTED was reported
    private var ended = false         // ENDED was reported
    private var failed = false        // an error message is shown in place of the video
    private var retrying = false      // "Try again" is getting a fresh link
    private var remembered = false    // the stream was noted as this video's last one
    private var live: LiveKeeper? = null // of [player]: knows whether it is live, and keeps it going
    private var reopening: Reopening? = null // the address was a playlist that did not look like one
    private var staysPaused = false   // the user had paused it when the system ended the app: it opens paused
    private var looks = 0             // how often that was looked at for this video
    private var localFile = false     // playing a downloaded file, not a stream
    private var torrent = false       // playing a torrent the app fetches itself, while it arrives
    private var givenBack = false     // the core was told that this player is done with it
    private var restored = false      // made again by the system: the address of a torrent can be from before the app was closed
    private var following: Job? = null // [followTorrent] of the video that plays
    private var status: TorrentStatus? = null // what [followTorrent] was told last
    private var startProgress = StartProgress()
    private var linking: Job? = null  // the link of the stream is being got ([getLink])
    private var stoppedReported = false
    private var pausedByStop = false
    private var lastPositionMs = 0L
    private var lastDurationMs = 0L

    // ------------------------------------------------------------------------------------
    // Life cycle
    // ------------------------------------------------------------------------------------

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        tvScreen(newBase)?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Made again by the system: with the episode that played last, not the one it was opened with.
        savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_INTENT, Intent::class.java) }?.let { intent = it }
        staysPaused = savedInstanceState?.getBoolean(STATE_PAUSED) == true || intent?.getBooleanExtra(STATE_PAUSED, false) == true
        intent?.removeExtra(STATE_PAUSED) // said once
        restored = savedInstanceState != null
        // "Try again" said where to start, but it was watched further since: the saved position knows.
        if (restored) intent?.removeExtra(PlayerIntents.EXTRA_START_MS)
        val request = playRequestFromBundle(intent?.getBundleExtra(PlayerIntents.EXTRA_REQUEST), PlayerIntents.streamOf(intent))
        // It was over, and a question about the next episode waited: played again it would take the
        // place of the next one in "continue watching".
        if (request == null || savedInstanceState?.getBoolean(STATE_OVER) == true) {
            finish()
            return
        }
        this.request = request
        current = WeakReference(this)
        askAhead(request)
        Scene.leaveTo(this)
        ui.title = request.title
        ui.subtitle = request.subtitle
        ui.film.shows(request)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        // As it was chosen before "Try again", or before the system closed the player for a while.
        (savedInstanceState?.getFloat(STATE_BRIGHTNESS, -1f) ?: intent?.getFloatExtra(STATE_BRIGHTNESS, -1f))?.takeIf { it >= 0 }?.let { screenAndSound.brightness = it }

        val prefs = PlayerPrefs(SharedPrefsStore(this, "player")).also { this.prefs = it }
        decodesSound = prefs.decodeSound
        ui.subtitleStyle = prefs.subtitleStyle
        ui.subtitleHeight = prefs.subtitleHeight
        soundOutput.watch()
        // Before the player: what the title had the last time is asked for at once.
        screen = ScreenRate(this, prefs, ::screenChanges)
        beginOnScreen(request)
        localFile = isDownloadedFile(request.url)
        torrent = isTorrentAddress(request.url) || (request.unresolved && request.stream?.let(Torrents.gate::fetches) == true)
        ui.otherPlayer = OtherPlayer.labelFor(request)
        choices = CarriedChoices.of(request.metaId, request.videoId)

        val view = try {
            createView().also { if (!request.unresolved) putPlayer(request, prefs) }
        } catch (t: Throwable) {
            Log.e(TAG, "player: the player did not start (${t.javaClass.simpleName})")
            release()
            failed = true
            ui.error = NO_PLAYER_MESSAGE
            null
        }

        // The film is on its way before the screen around it is drawn for the first time: that takes a weak television a while.
        if (view != null) {
            followTorrent(request)
            if (request.unresolved) {
                getLink(request)
            } else {
                load(request)
                nextUp.start(request)
            }
        }

        setContent {
            PlayerScreen(
                state = ui,
                videoView = view,
                onBack = { finish() },
                onHideControls = ::hideControls,
                onRetry = ::retry,
                onOtherStreams = ::otherStreams,
                hasOthers = request.stream != null && !localFile,
                onSubtitleStyle = ::setSubtitleStyle,
                onSubtitleChoice = ::chooseSubtitle,
                onAudioChoice = ::chooseAudio,
                onSpeedChoice = ::chooseSpeed,
                onCloseMenu = ::closeMenu,
                nextUp = nextUp,
                skipIntro = skipIntro,
                onSeekTo = { player?.seekTo(it) },
                onGoLive = { live?.goLive() },
                otherPlayer = ui.otherPlayer,
                onOtherPlayer = ::openElsewhere,
                tv = if (onTv) tvDoes else null,
                playingId = { this.request?.videoId.orEmpty() },
                season = { this.request?.season },
                onSubtitleDelay = ui::delaySubtitles,
                onSubtitleHeight = ::setSubtitleHeight,
                onSoundDelay = ::setSoundDelay,
                onMenuCovers = {
                    ui.menuCovers = it
                    placeSubtitles()
                },
            )
        }

        if (view != null) {
            watchProgress()
            if (!localFile) lifecycleScope.launch { askWhenWifiIsGone() }
        }
    }

    /** What [load] needs is asked for while the player is still being built. */
    private fun askAhead(request: PlayRequest) {
        AddonSubtitles.prefetch(request.kind, request.videoId)
        resumesAt = lifecycleScope.async(Dispatchers.IO) { runCatching { CoreProvider.get().resumePosition(request.metaId, request.videoId) }.getOrDefault(0L) }
    }

    /**
     * The player opened before there was a link ([opensAtOnce]): it is got here, and the video
     * opened with it. Leaving the player ends that, and with it the search for people.
     */
    private fun getLink(request: PlayRequest) {
        val stream = request.stream ?: return
        linking = lifecycleScope.launch {
            val playable = try {
                linkOf(stream)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "player: no link for the stream (${t.javaClass.simpleName})")
                if (!isFinishing) fail(t.userMessage())
                return@launch
            }
            val prefs = prefs
            if (isFinishing || failed || prefs == null) {
                releaseTorrent(playable.url)
                return@launch
            }
            val ready = request.copy(url = playable.url, headers = playable.headers)
            this@PlayerActivity.request = ready
            // Made again by the system, it opens this link.
            intent = PlayerIntents.intent(this@PlayerActivity, ready)
            torrent = isTorrentAddress(ready.url)
            ui.otherPlayer = OtherPlayer.labelFor(ready)
            try {
                putPlayer(ready, prefs)
            } catch (t: Throwable) {
                Log.e(TAG, "player: the player did not start (${t.javaClass.simpleName})")
                showError(NO_PLAYER_MESSAGE, canRetry = false)
                return@launch
            }
            nextUp.start(ready)
            load(ready)
        }
    }

    /**
     * The link of [stream], got while somebody looks: what failed behind another app is tried
     * once more when the player is seen again. (Android takes the network from an app that is away for a while.)
     */
    private suspend fun linkOf(stream: StreamItem): PlayableStream {
        while (true) {
            try {
                lifecycle.withStarted { }
                return CoreProvider.await().openStream(stream)
            } catch (t: CoreException) {
                if (foreground || isFinishing) throw t
            }
        }
    }

    /** The player for [request]'s video, not opened yet. */
    private fun newPlayer(request: PlayRequest, prefs: PlayerPrefs): ExoPlayer {
        // Addon-supplied headers: names checked, line breaks and control characters removed.
        val headers = if (localFile) emptyList() else sanitizeHeaders(request.headers)
        failedDecoders += decoderBans.leftOutFor(videoKey(request))
        // (A torrent's own file is no placeholder clip, however small: its addon may have named the size of the whole torrent.)
        val stream = if (localFile) null else OpenedStream(Uri.parse(request.url), request.stream?.sizeBytes.takeIf { !torrent }, isFilm = !Kinds.hasLogo(request.kind))
        // A downloaded file is read again in no time.
        val keepMs = if (localFile) 0 else backBufferMs(
            request.stream?.sizeBytes, movie = request.season == null && request.episode == null,
            text = listOfNotNull(request.stream?.name, request.stream?.description, request.stream?.filename).joinToString(" "),
        )
        val screen = screen
        val player = buildPlayer(
            this, headers, prefs.subtitleLanguage, subtitleLinks, failedDecoders, stream, keepMs,
            held = { screen?.holds == true }, decodesSound = { decodesSound }, onRate = if (onTv && prefs.matchRate) screen?.let { it::found } else null,
            subtitleDelayMs = { ui.subtitleDelay }, soundDelayMs = { ui.soundDelay },
        )
        if (screen?.holds == true) player.setHandleAudioBecomingNoisy(false)
        this.player = player
        live?.release()
        live = LiveKeeper(player, request.kind, LIVE_RETRY_MS, liveOwner).also(player::addListener)
        player.addListener(listener)
        player.addAnalyticsListener(decoderLog)
        if (choices.speed != 1f) player.setPlaybackSpeed(choices.speed)
        filmWatch.start(player, localFile)
        return player
    }

    // -- the rate of the screen

    private fun beginOnScreen(request: PlayRequest) {
        screen?.begins(request.metaId.takeIf { it.isNotBlank() }, isFilm = !Kinds.hasLogo(request.kind))
    }

    private fun tellScreen() {
        screen?.shows(foreground && !failed && !ui.inPip)
    }

    /** [ScreenRate.holds] is another: the screen begins to go to the rate of the film, or is there. */
    private fun screenChanges() {
        val player = player ?: return
        val holds = screen?.holds == true
        // Where the sound goes over the same cable, that is gone for a moment, too. Nobody has pulled anything out.
        player.setHandleAudioBecomingNoisy(!holds)
        if (holds) return waitForScreen(player)
        screenAtMs = SystemClock.elapsedRealtime()
        if (noLongerWaits()) player.playWhenReady = true
    }

    /** What plays already stops. (What is still loading does not begin: [FilmLoadControl].) */
    private fun waitForScreen(player: ExoPlayer) {
        if (waitsForScreen || !player.playWhenReady || player.playbackState != Player.STATE_READY) return
        startWaiting()
        player.playWhenReady = false
    }

    private fun startWaiting() {
        waitsForScreen = true
        // (They would come up as in a film that somebody has paused.)
        playerView?.let { view ->
            autoShows = view.controllerAutoShow
            view.controllerAutoShow = false
        }
    }

    /** True: it did wait, and would play now. */
    private fun noLongerWaits(): Boolean {
        if (!waitsForScreen) return false
        waitsForScreen = false
        playerView?.controllerAutoShow = autoShows && !ui.live
        return true
    }

    /** HLS and DASH: what they are made of does not pass [FilmExtractors]. Their rate is in the list, or in the pictures as they are shown. */
    private fun watchPictures(player: ExoPlayer) {
        val screen = screen ?: return
        if (!onTv || prefs?.matchRate != true || player.currentManifest == null) return
        val length = player.duration
        if (!player.isCurrentMediaItemLive && length != C.TIME_UNSET && length < SHORT_MS) return
        var told = false
        player.setVideoFrameMetadataListener { timeUs, _, format, _ ->
            when {
                told -> Unit
                knownRate(format.frameRate.toDouble()) == null -> screen.picture(timeUs)
                else -> {
                    told = true
                    screen.found(format.frameRate)
                }
            }
        }
    }

    /**
     * The sound could not be opened, or broke off, while the screen changed: with it the way to the receiver was gone for a
     * moment. That is over by now. Once for each video. True: it is opened again.
     */
    private fun retryAfterScreen(error: PlaybackException): Boolean {
        val player = player ?: return false
        val changes = screen?.holds == true || screenAtMs > 0 && SystemClock.elapsedRealtime() - screenAtMs < SCREEN_SOUND_MS
        if (!error.isOfSoundOutput() || !changes || soundRetried) return false
        soundRetried = true
        Log.w(TAG, "player: the sound failed while the screen changed, it is started again")
        if (foreground) player.prepare() else pendingPrepare = true
        return true
    }

    /**
     * The television or amplifier does not take the sound as it is in the file, though the device says it does: the film is
     * opened again where it was, and its sound is decoded here. True if that was done.
     */
    private fun retryDecoded(error: PlaybackException): Boolean {
        val player = player ?: return false
        if (!error.isOfSoundOutput() || decodesSound) return false
        decodesSound = true
        Log.w(TAG, "player: the sound was not taken as it is, it is decoded here")
        if (foreground) player.prepare() else pendingPrepare = true
        return true
    }

    private fun PlaybackException.isOfSoundOutput() =
        errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED || errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED

    /** The player for [request], in the view that is there. */
    private fun putPlayer(request: PlayRequest, prefs: PlayerPrefs) {
        val player = newPlayer(request, prefs)
        playerView?.player = forControls(player)
        openSession(player)
    }

    private fun forControls(player: ExoPlayer): Player = if (torrent) LoadedPlayer(player) { status } else player

    private fun createView(): PlayerView {
        val tv = Platform.current.isTv
        val view = if (tv) layoutInflater.inflate(R.layout.player_tv, FrameLayout(this), false) as PlayerView else PlayerView(this)
        if (tv) quietForTv(view)
        playerView = view
        view.setBackgroundColor(Color.BLACK)
        // Until the video is ready the screen shows its own spinner ([PlayerUiState.waiting]) and no
        // controller; after that the view's spinner shows a longer buffering ([updateSpinner]).
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        view.useController = false
        view.setShowSubtitleButton(true)
        view.setShowPreviousButton(false)
        view.setShowNextButton(false)
        view.controllerShowTimeoutMs = if (tv) TV_CONTROLS_HIDE_MS else CONTROLS_HIDE_MS
        view.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                // (They also come by themselves, when the film is paused by something else.)
                if (tv && visibility == View.VISIBLE && !ui.controlsVisible) ui.film.goTo(TvKey.Play)
                ui.controlsVisible = visibility == View.VISIBLE
                placeSubtitles()
            },
        )
        // The title bar follows the controller's fade frame by frame. The controller reports
        // "hidden" only at the end of its fade-out; its scrim's alpha is what it shows meanwhile.
        val controller = view.findViewById<View>(androidx.media3.ui.R.id.exo_controller)
        val scrim = view.findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)
        val subtitleButton = view.findViewById<View>(androidx.media3.ui.R.id.exo_subtitle)
        view.viewTreeObserver.addOnPreDrawListener {
            // The controller turns its subtitle button off, at every change of tracks, when the
            // video has no subtitles. The menu behind it lists [lateSubtitles] too.
            if (lateSubtitles.isNotEmpty() && subtitleButton?.isEnabled == false) {
                subtitleButton.isEnabled = true
                subtitleButton.alpha = 1f
            }
            val alpha = if (view.useController && controller?.visibility == View.VISIBLE) (scrim?.alpha ?: 1f).coerceIn(0f, 1f) else 0f
            if (ui.controlsAlpha != alpha) ui.controlsAlpha = alpha
            true
        }
        installTapGestures(view)
        // The subtitle and settings buttons open the player's own menus ([PlayerMenuPanel]), not
        // the controller's popups, which lie half-transparent over the controls and cut off
        // their last line.
        view.findViewById<View>(androidx.media3.ui.R.id.exo_subtitle)?.setOnClickListener { openMenu(PlayerMenu.SUBTITLES) }
        view.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener { openMenu(PlayerMenu.SETTINGS) }
        if (!tv) addAudioButton(view)
        // The 10 s buttons show only "10": a screen reader names them by what they do.
        val step = (SEEK_STEP_MS / 1000).toInt()
        speakAs(view.findViewById(androidx.media3.ui.R.id.exo_rew_with_amount), "Rewind $step seconds")
        speakAs(view.findViewById(androidx.media3.ui.R.id.exo_ffwd_with_amount), "Forward $step seconds")
        // Media3 names the CC button "Enable/Disable subtitles" (a toggle); here it opens the
        // subtitle menu (tracks and style).
        speakAs(view.findViewById(androidx.media3.ui.R.id.exo_subtitle), "Subtitles")
        speakAs(view.findViewById(androidx.media3.ui.R.id.exo_settings), "Speed")
        applySubtitleStyle(ui.subtitleStyle)
        return view
    }

    /** Between the controller's own ones for the subtitles and the settings, and like them. */
    private fun addAudioButton(view: PlayerView) {
        val settings = view.findViewById<ImageView>(androidx.media3.ui.R.id.exo_settings) ?: return
        val row = settings.parent as? ViewGroup ?: return
        audioButton = ImageButton(this).apply {
            id = View.generateViewId()
            setImageResource(R.drawable.audio_tracks)
            background = settings.background?.constantState?.newDrawable(resources)
            scaleType = settings.scaleType
            setPadding(settings.paddingLeft, settings.paddingTop, settings.paddingRight, settings.paddingBottom)
            contentDescription = "Audio"
            visibility = View.GONE
            setOnClickListener { openMenu(PlayerMenu.AUDIO) }
            row.addView(this, row.indexOfChild(settings), ViewGroup.MarginLayoutParams(settings.layoutParams as ViewGroup.MarginLayoutParams))
        }
    }

    private var audioButton: View? = null

    /**
     * Headset, Bluetooth and other media buttons, and the buttons of the picture-in-picture
     * window. Its id is unique: on "Try again" a new player starts while this one is still
     * closing.
     */
    private fun openSession(player: ExoPlayer) {
        val forSession = SessionPlayer(player, hasNext = nextUp.state.value.next != null) { main.post { if (!isFinishing) nextUp.next() } }
        sessionPlayer = forSession
        val open = session
        if (open != null) {
            open.player = forSession
            return
        }
        session = runCatching {
            MediaSession.Builder(this, forSession).setId("streamdl-player-${System.identityHashCode(this)}")
                .setCallback(
                    object : MediaSession.Callback {
                        override fun onPlayerInteractionFinished(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, playerCommands: Player.Commands) =
                            nextUp.touched()
                    },
                ).build()
        }.getOrNull()
    }

    /**
     * [button] is named [label] for accessibility, not by the text it shows. The controller sets
     * its own description again on every update; this delegate has the last word.
     */
    private fun speakAs(button: View?, label: String) {
        button ?: return
        ViewCompat.setAccessibilityDelegate(
            button,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.text = null
                    info.contentDescription = label
                }
            },
        )
    }

    /**
     * One tap shows or hides the controls (as [PlayerView] does by itself), a double tap on the
     * left or right part seeks 10 s back or forward, in the middle it pauses or resumes. A finger
     * that slides changes the time, the brightness or the volume ([PlayerSwipe]). Touches on the controls themselves never get here.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun installTapGestures(view: PlayerView) {
        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    swiping = null
                    swipeOver = false
                    return true
                }

                override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                    if (e1 == null || swipeOver) return false
                    // A second finger: something else is meant.
                    if (e2.pointerCount > 1 || failed || ended || ui.inPip) {
                        endSwipe(view, seek = false)
                        return false
                    }
                    val swipe = swiping ?: PlayerSwipe(e1.x, e1.y, view.width.toFloat(), view.height.toFloat(), resources.displayMetrics.density, swipeStart()).also { swiping = it }
                    val now = swipe.move(e2.x - e1.x, e2.y - e1.y)
                    when (now) {
                        is Swipe.Brightness -> screenAndSound.brightness = now.level
                        is Swipe.Volume -> screenAndSound.setVolume(now.level)
                        is Swipe.Seek, null -> {}
                    }
                    ui.swipe = now
                    return true
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    view.performClick()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val player = player ?: return false
                    if (!loaded || failed || ui.inPip) return false
                    // A broadcast without a past to go to: there is only pause.
                    val seeks = live?.let { !it.live || it.window } != false
                    when {
                        !seeks -> if (player.playWhenReady) player.pause() else player.play()
                        e.x < view.width * 0.4f -> player.seekBack()
                        e.x > view.width * 0.6f -> player.seekForward()
                        player.playWhenReady -> player.pause()
                        else -> player.play()
                    }
                    return true
                }
            },
        )
        // A finger that rests before it slides still slides.
        detector.setIsLongpressEnabled(false)
        view.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP -> endSwipe(view, seek = true)
                MotionEvent.ACTION_CANCEL -> endSwipe(view, seek = false)
            }
            true
        }
    }

    private val screenAndSound by lazy { ScreenAndSound(this) }
    private var swiping: PlayerSwipe? = null
    private var swipeOver = false   // nothing more comes of this touch

    private fun swipeStart(): SwipeStart {
        val player = player?.takeIf { loaded && !ui.live && it.isCurrentMediaItemSeekable }
        return SwipeStart(
            positionMs = player?.currentPosition ?: 0,
            durationMs = player?.duration?.takeIf { it != C.TIME_UNSET } ?: 0,
            brightness = screenAndSound.brightness,
            volume = screenAndSound.volume,
        )
    }

    private fun endSwipe(view: PlayerView, seek: Boolean) {
        val swipe = ui.swipe as? Swipe.Seek
        ui.swipe = null
        swiping = null
        swipeOver = true
        if (!seek || swipe == null || abs(swipe.byMs) < MIN_SEEK_MS || !loaded || failed || ended) return
        // (Through the view's player, as the seek bar does it.)
        (view.player ?: player)?.seekTo(swipe.toMs)
    }

    private fun load(request: PlayRequest) {
        if (localFile && !isFileThere(this, request.url)) {
            showError("This file is no longer on the device.", canRetry = false)
            return
        }
        // "Try again" after a failure in the middle: go on where it stopped, not at the saved position.
        val startMs = intent?.getLongExtra(PlayerIntents.EXTRA_START_MS, -1L) ?: -1L
        loading = lifecycleScope.launch {
            // (Most often it is there already: the streams sheet and the title's page ask early.)
            val fromAddons = AddonSubtitles.request(request.kind, request.videoId)
            val subtitlesJob = async { subtitlesAtStart(request, fromAddons) }
            val resumeMs = if (startMs >= 0) startMs else resumesAt?.await() ?: 0L
            startProgress.resumes = resumeMs > 0
            val player = player ?: return@launch
            if (failed) return@launch
            val waitsSince = SystemClock.elapsedRealtime()
            val subtitles = subtitlesJob.await()
            if (fromAddons != null) {
                val said = if (fromAddons.isCompleted) "they have answered" else "they have not answered yet"
                Log.i(TAG, "player: the video waited ${SystemClock.elapsedRealtime() - waitsSince} ms for the subtitles of the addons, $said")
            }
            if (this@PlayerActivity.player !== player || failed) return@launch
            val item = mediaItem(request, subtitles, RESUME_BACK_MS)
            resumedAtMs = resumeMs.coerceAtLeast(0)
            if (resumeMs > 0) player.setMediaItem(item, resumeMs) else player.setMediaItem(item)
            // Left while it was still loading (Home during the spinner): nothing is opened and
            // nothing plays behind the scenes. onStart continues it. No audio focus (a phone
            // call): the player itself stays paused.
            if (!foreground && !staysPaused) pausedByStop = true
            player.playWhenReady = foreground && !staysPaused
            staysPaused = false
            if (foreground) openVideo(player) else pendingPrepare = true
            if (fromAddons != null) awaitLateSubtitles(request, fromAddons)
        }
    }

    private fun watchProgress() {
        // Where the video is, for "Skip intro" and the next episode's card.
        lifecycleScope.launch {
            while (isActive) {
                delay(NEXT_UP_TICK_MS)
                val player = player ?: continue
                if (!foreground || !loaded || ended || failed || ui.live) continue
                skipIntro.onPosition(player.currentPosition, player.duration)
                val length = player.duration
                val isLoaded = length != C.TIME_UNSET && player.bufferedPosition >= length - LOADED_MS
                nextUp.onPosition(player.currentPosition, length, player.playbackParameters.speed, isLoaded)
            }
        }
        // While it says how loading goes, the subtitle that stands still would be behind the text.
        lifecycleScope.launch {
            snapshotFlow { ui.buffering && ui.loadingText != null && !ui.inPip }.collect { said -> playerView?.subtitleView?.alpha = if (said) 0f else 1f }
        }
        lifecycleScope.launch { nextUp.state.collect { sessionPlayer?.hasNext = it.next != null && !ui.live } }
        // A live stream that broke off with the connection is opened again as soon as that is back.
        lifecycleScope.launch { Connectivity.observe(this@PlayerActivity).collect { online -> if (online) live?.onOnline() } }
        // PROGRESS about every 10 s while playing.
        lifecycleScope.launch {
            while (isActive) {
                delay(10_000)
                // Not after a failure either: STOPPED was its last report ("Try again" clears the message).
                if (started && !ended && !failed && player?.isPlaying == true) report(PlaybackEvent.PROGRESS)
            }
        }
    }

    /**
     * A torrent the app fetches itself: says how that goes while the video waits for it, and
     * how much is there while the seek bar is on screen.
     */
    private fun followTorrent(request: PlayRequest) {
        following?.cancel()
        ui.loadingText = null
        ui.loadingProgress = null
        startProgress = StartProgress()
        status = null
        val stream = request.stream.takeIf { torrent } ?: return
        following = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val waits = ui.waiting || ui.buffering
                    val asks = waits || ui.controlsVisible
                    if (asks) status = runCatching { CoreProvider.await() }.getOrNull()?.let { askTorrentStatus(it, stream) }
                    ui.loadingText = if (waits) torrentStatusText(status) else null
                    ui.loadingProgress = if (ui.waiting) startProgress.next(status) else null
                    // (Often while the seek bar is there: after a jump the last answer counts from the old place.)
                    delay(if (ui.controlsVisible) 250L else 1_000L)
                }
            }
        }
    }

    /**
     * This player is done with its torrent: the core stops fetching it. Not when the system
     * only closes the activity to save memory: it can come back to the same address, and the
     * core closes a torrent nobody reads from by itself.
     */
    private fun giveBackTorrent() {
        if (!torrent || givenBack) return
        givenBack = true
        request?.let { releaseTorrent(it.url, finished = ended) }
    }

    /**
     * Torrents use mobile data only if the user allows it. That was settled before this one was
     * opened; when the Wi-Fi goes while it plays it stops, and "Try again" goes on with mobile data.
     */
    private suspend fun askWhenWifiIsGone() {
        var wifi = false
        Connectivity.observeState(this).collectLatest { network ->
            if (!network.online) return@collectLatest
            if (!network.metered) wifi = true
            if (!network.metered || !wifi || Torrents.gate.prefs.value.mobileData) return@collectLatest
            delay(WIFI_GONE_MS) // it can be back in a moment
            wifi = false
            if (!torrent || failed || ended || isFinishing) return@collectLatest
            fail(MOBILE_DATA_MESSAGE)
            // What is ahead of the player is not loaded either, nor the next episode.
            giveBackTorrent()
            nextUp.stop()
        }
    }

    /** A live channel does not go on loading behind another app. */
    private val stopLoading = Runnable {
        if (!foreground && !failed && !ended && live?.rest() == true) pendingPrepare = true
    }

    /**
     * A film that was left on a television with the Home button keeps its decoder and its memory for a while: who comes back
     * soon goes on at once. After that other apps need them more. It is opened again where it was, behind the curtain.
     */
    private val letGo = Runnable {
        val player = player
        if (player == null || foreground || failed || ended || player.playWhenReady || player.playbackState == Player.STATE_IDLE) return@Runnable
        Log.i(TAG, "player: nobody came back, the film is closed for now")
        notePosition()
        player.stop()
        wasLetGo = true
        pendingPrepare = true
        ui.waiting = true
        ui.pictured = false
        playerView?.let { view ->
            view.hideController()
            view.useController = false
        }
    }

    /**
     * Tells the player to open the video it was given (the link is asked, decoders are taken).
     * Only while the player is on screen: see [pendingPrepare].
     */
    private fun openVideo(player: ExoPlayer) {
        pendingPrepare = false
        openedAtMs = SystemClock.elapsedRealtime()
        waitsSinceMs = 0
        if (live?.wake() != true) player.prepare()
        // [ui.waiting] stays set until the video is ready ([onReady]): Back and the title stay
        // reachable meanwhile.
    }

    /** [request]'s video with [subtitles] as extra tracks. It may begin up to [backMs] before the place it is opened at: see [FilmPeriod]. */
    private fun mediaItem(request: PlayRequest, subtitles: List<MediaItem.SubtitleConfiguration>, backMs: Long = REOPEN_BACK_MS): MediaItem {
        subtitleFiles = subtitles
        subtitles.forEach { subtitleLinks += it.uri.toString() }
        return MediaItem.Builder()
            .setUri(if (localFile) fileAddress(request.url) else reopening?.uri ?: Uri.parse(request.url))
            .setMimeType(reopening?.mimeType)
            .setTag(StartsBefore(backMs))
            // For the media session (a headset's display, the system's media controls): names only.
            .setMediaMetadata(MediaMetadata.Builder().setTitle(request.title).setSubtitle(request.subtitle).build())
            .setSubtitleConfigurations(subtitles)
            .build()
    }

    /**
     * The subtitle files to open the video with: those saved with a download, those that came with
     * the stream, and those the installed subtitle addons (e.g. OpenSubtitles) have for it
     * ([fromAddons]; null: they cannot be asked). The addons' are an extra the video hardly waits for: not at all when
     * it is on the device, or the user has subtitles off or one of the first two in the language they want, else a
     * moment ([STREAM_SUBTITLES_WAIT_MS]). What comes later is [lateSubtitles].
     */
    private suspend fun subtitlesAtStart(request: PlayRequest, fromAddons: Deferred<List<SubtitleTrack>>?): List<MediaItem.SubtitleConfiguration> {
        if (localFile) {
            try {
                savedSubtitles = withContext(Dispatchers.IO) { CoreProvider.get().savedSubtitles(request.metaId, request.videoId) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "player: no saved subtitles (${t.javaClass.simpleName})")
            }
        }
        val preferred = preferredSubtitleLanguages()
        val ofStream = request.stream?.subtitles.orEmpty()
        val own = addonSubtitles(emptyList(), preferred, savedSubtitles, ofStream)
        val waitMs = when {
            localFile || fromAddons == null || fromAddons.isCompleted || prefs?.subtitleLanguage == "" -> 0L
            own.any { it.language == preferred.firstOrNull() } -> 0L
            else -> STREAM_SUBTITLES_WAIT_MS
        }
        val tracks = when {
            fromAddons == null -> null
            fromAddons.isCompleted -> fromAddons.await()
            waitMs > 0 -> withTimeoutOrNull(waitMs) { fromAddons.await() }
            else -> null
        }
        return if (tracks.isNullOrEmpty()) own else addonSubtitles(tracks, preferred + downloadLanguages(), savedSubtitles, ofStream, mostOfOwn)
    }

    /** So many of the addons' files in a language of the user's. A television has them in one long list. */
    private val mostOfOwn get() = if (onTv) 2 else 6

    /** The video is being opened: whatever subtitle files the addons send now are [lateSubtitles]. */
    private suspend fun awaitLateSubtitles(request: PlayRequest, fromAddons: Deferred<List<SubtitleTrack>>) {
        val tracks = fromAddons.await()
        if (player == null || failed || ended || tracks.isEmpty()) return
        val known = subtitleFiles.map { it.uri }.toSet()
        lateSubtitles = addonSubtitles(tracks, preferredSubtitleLanguages() + downloadLanguages(), savedSubtitles, request.stream?.subtitles.orEmpty(), mostOfOwn).filter { it.uri !in known }
        // Its subtitle button may have to be turned on (see [createView]), also when nothing moves.
        playerView?.invalidate()
        refreshMenu()
        takeLateSubtitles()
    }

    /**
     * [lateSubtitles] are there and the video plays: it is opened again with them if they are in
     * a language the user prefers to what is shown now. Not when subtitles are off, and not when
     * a track was chosen by hand in this video.
     */
    private fun takeLateSubtitles() {
        val player = player ?: return
        if (lateSubtitles.isEmpty() || !started || failed || ended || prefs?.subtitleLanguage == "") return
        if (player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_TEXT }) return
        val shown = menuTracks(player.currentTracks, C.TRACK_TYPE_TEXT).firstOrNull { (group, i) -> group.isTrackSelected(i) }
        // A track with no language counts as one that is not known, not as "none".
        val language = shown?.let { (group, i) -> group.getTrackFormat(i).language ?: C.LANGUAGE_UNDETERMINED }
        if (lateSubtitlesHelp(language, lateSubtitles.map { it.language }, preferredSubtitleLanguages())) reopenWithLateSubtitles(null)
    }

    /** What the user had chosen when the video was opened again, by place: its tracks are new ones then. */
    private class Reopened(val subtitleId: String?, val audio: Int?)

    /** Opens the video again where it is, now with [lateSubtitles] too, and shows the one with [subtitleId] (null: the best by language). */
    private fun reopenWithLateSubtitles(subtitleId: String?) {
        val player = player ?: return
        val request = request ?: return
        val parameters = player.trackSelectionParameters
        val audio = menuTracks(player.currentTracks, C.TRACK_TYPE_AUDIO)
            .indexOfFirst { (group, i) -> parameters.overrides[group.mediaTrackGroup]?.trackIndices?.contains(i) == true }
        afterReopening = Reopened(subtitleId, audio.takeIf { it >= 0 })
        Log.i(TAG, "player: opened again for ${lateSubtitles.size} late subtitles (${if (subtitleId != null) "chosen by hand" else "in a better language"})")
        val item = mediaItem(request, subtitleFiles + lateSubtitles)
        lateSubtitles = emptyList()
        // An open menu lists the tracks of before. (On a phone it waits for the new ones: [refreshMenu].)
        if (onTv) closePanels()
        // The picture stays on screen until the next one is there, instead of turning black.
        playerView?.setKeepContentOnPlayerReset(true)
        // Playing goes on by itself once it is loaded; a paused video stays paused.
        player.setMediaItem(item, player.currentPosition.coerceAtLeast(0))
        if (player.playbackState == Player.STATE_IDLE) {
            if (foreground) player.prepare() else pendingPrepare = true
        }
    }

    /** The tracks of the video that was opened again are known: [afterReopening] is chosen in them. */
    private fun chooseAfterReopening(tracks: Tracks) {
        val wanted = afterReopening ?: return
        val player = player ?: return
        afterReopening = null
        val parameters = player.trackSelectionParameters.buildUpon()
        wanted.audio?.let { menuTracks(tracks, C.TRACK_TYPE_AUDIO).getOrNull(it) }?.let { (group, i) ->
            parameters.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
        }
        // Media3 puts the number of the source before the id it was given ("1:addon:...").
        wanted.subtitleId?.let { id -> menuTracks(tracks, C.TRACK_TYPE_TEXT).firstOrNull { (group, i) -> group.getTrackFormat(i).id?.endsWith(id) == true } }
            ?.let { (group, i) -> parameters.showSubtitle(group, i) }
        player.trackSelectionParameters = parameters.build()
    }

    private fun TrackSelectionParameters.Builder.showSubtitle(group: Tracks.Group, track: Int) =
        setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track))
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setIgnoredTextSelectionFlags(0)

    override fun onStart() {
        super.onStart()
        foreground = true
        tellScreen()
        main.removeCallbacks(stopLoading)
        main.removeCallbacks(letGo)
        nextUp.setActive(true)
        // After a failure STOPPED was reported for good: nothing plays any more.
        if (!failed) stoppedReported = false
        if (pausedByStop) {
            pausedByStop = false
            // Never behind an error message: what failed stays paused.
            if (!failed) player?.let { if (screen?.holds == true && it.playbackState == Player.STATE_READY) startWaiting() else it.playWhenReady = true }
        }
        val player = player ?: return
        if (failed) return
        // Left before the video was open: it is opened now.
        if (pendingPrepare) openVideo(player)
        // It became ready while nobody saw it (onReady did nothing then).
        if (!started && player.playbackState == Player.STATE_READY) onReady()
    }

    override fun onStop() {
        // Left the player (also: picture-in-picture closed): stop playing and save the position
        // now; onDestroy may come late or never.
        foreground = false
        nextUp.setActive(false)
        val player = player
        val waited = noLongerWaits()
        if (player != null && !started && !ended && !failed && !isFinishing) {
            // Still loading: without this the file would start playing once it is open, with
            // sound, from an activity nobody sees.
            if (player.playWhenReady || waited) pausedByStop = true
            player.playWhenReady = false
            // And it does not go on loading there: the link and the decoders are given back.
            // The player keeps the video and where to start it; onStart opens it again.
            if (player.playbackState != Player.STATE_IDLE) {
                player.stop()
                pendingPrepare = true
            }
        }
        if (player != null && started && !ended && !failed) {
            if (player.playWhenReady || waited) {
                pausedByStop = !isFinishing && !ui.inPip
                stoppedReported = true // the pause below must not be reported as PAUSED
                player.playWhenReady = false
            }
            stoppedReported = true
            report(PlaybackEvent.STOPPED)
            if (ui.live && !isFinishing) main.postDelayed(stopLoading, LIVE_KEPT_MS)
            // (A torrent goes by rules of its own.)
            if (onTv && !ui.live && !torrent && !isFinishing) main.postDelayed(letGo, FILM_KEPT_MS)
        }
        if (ui.inPip && !isFinishing) finish()
        tellScreen()
        super.onStop()
    }

    override fun onDestroy() {
        release()
        soundOutput.leave()
        screen?.close()
        if (isFinishing) giveBackTorrent()
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    /** Frees the player. After this nothing touches it any more. */
    private fun release() {
        main.removeCallbacksAndMessages(null)
        live?.release()
        filmWatch.stop()
        nextUp.stop()
        closeSession()
        val player = player ?: return
        notePosition()
        this.player = null
        playerView?.player = null
        runCatching { player.removeListener(listener) }
        runCatching { player.release() }
    }

    /** No media button reaches the player any more. */
    private fun closeSession() {
        val session = session ?: return
        this.session = null
        sessionPlayer = null
        runCatching { session.release() }
    }

    /** Used when another video is opened while this player is still alive. */
    private fun closeNow() {
        if (player != null && started && !ended && !failed && !stoppedReported) {
            stoppedReported = true
            report(PlaybackEvent.STOPPED)
        }
        release()
        giveBackTorrent()
        finish()
    }

    // ------------------------------------------------------------------------------------
    // Next episode
    // ------------------------------------------------------------------------------------

    private val nextUpPlayer = object : NextUpPlayer {
        override fun playNext(request: PlayRequest, finished: Boolean) {
            // (It waits for this player, see [warm], and nobody else lets go of it.)
            if (isFinishing) WarmFilms.cool() else switchTo(request, finished)
        }

        override fun chooseNext(request: PlayRequest, finished: Boolean) {
            if (isFinishing) return
            // Not finished: closing the player reports STOPPED, as Back does.
            if (finished) reportEnded()
            CarriedChoices.keepFor(request.metaId, request.videoId, choicesNow())
            PlayerLauncher.requestOtherStreams(request)
            finish()
        }

        override fun closePlayer() = finish()

        override fun warm(request: PlayRequest) {
            if (!Kinds.hasLogo(request.kind)) WarmFilms.warm(this@PlayerActivity, request.url, request.headers, keepMs = NEXT_KEPT_MS)
        }

        override fun cool() = WarmFilms.cool()
    }

    /**
     * Plays [next] in the place of what plays now: in the same activity, so that it also works
     * in the picture-in-picture window (an activity started from there would leave it). A new
     * player, as for every video; the view, the session and the user's choices stay.
     */
    private fun switchTo(next: PlayRequest, finished: Boolean) {
        val prefs = prefs ?: return
        val view = playerView ?: return
        val old = player ?: return
        choices = choicesNow()
        if (finished) reportEnded() else if (started && !ended && !failed) report(PlaybackEvent.STOPPED)
        giveBackTorrent()
        // Nothing of the old video is heard of any more.
        old.removeListener(listener)
        loading?.cancel()
        main.removeCallbacks(showSpinner)
        askAhead(next)

        // As in a new activity.
        subtitleLinks.clear()
        savedSubtitles = emptyList()
        subtitleFiles = emptyList()
        lateSubtitles = emptyList()
        afterReopening = null
        failedDecoders.clear()
        blamedDecoders.clear()
        decoderRetries = 0
        hiccups = 0
        hiccupAtMs = null
        openedAtMs = 0
        resumedAtMs = 0
        resumeChecked = false
        pendingPrepare = false
        loaded = false
        started = false
        ended = false
        failed = false
        retrying = false
        remembered = false
        stoppedReported = false
        pausedByStop = false
        wasLetGo = false
        noLongerWaits()
        soundRetried = false
        choicesMade = false
        lastPositionMs = 0
        lastDurationMs = 0
        reopening = null
        looks = 0
        ui.live = false
        ui.behindLive = false
        ui.reconnecting = false
        showLiveControls()
        localFile = isDownloadedFile(next.url)
        torrent = isTorrentAddress(next.url)
        ui.otherPlayer = OtherPlayer.labelFor(next)
        givenBack = false
        ui.buffering = false
        request = next
        intent = PlayerIntents.intent(this, next)
        ui.title = next.title
        ui.subtitle = next.subtitle
        ui.film.shows(next)
        closePanels()
        ui.delaySubtitles(0)
        ui.error = null
        ui.waiting = true
        ui.pictured = false
        view.hideController()
        view.useController = false
        view.setKeepContentOnPlayerReset(false)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        ui.controlsVisible = false
        placeSubtitles()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val player = try {
            newPlayer(next, prefs)
        } catch (t: Throwable) {
            Log.e(TAG, "player: the player did not start (${t.javaClass.simpleName})")
            null
        }
        view.player = player?.let(::forControls)
        if (player != null) openSession(player) else closeSession()
        // Last: the session and the view have let go of it.
        runCatching { old.release() }
        if (player == null) {
            this.player = null
            showError(NO_PLAYER_MESSAGE, canRetry = false)
            return
        }
        // (Not before: until then [player] was the old one.)
        beginOnScreen(next)
        tellScreen()
        skipIntro.reset()
        nextUp.start(next)
        followTorrent(next)
        load(next)
    }

    private fun reportEnded() {
        if (!started || ended || failed) return
        ended = true
        report(PlaybackEvent.ENDED)
    }

    /** The video is over: the next episode comes, or a question about it, or the player closes. */
    private fun goOnOrClose() {
        ended = true
        report(PlaybackEvent.ENDED)
        // Nothing to control any more; the card has its own buttons.
        closePanels()
        playerView?.let { view ->
            view.hideController()
            view.useController = false
        }
        // Not from here: this is a call of the player that may be replaced now.
        main.post { if (!isFinishing && ended && !nextUp.onEnded()) finish() }
    }

    /** The speed and the tracks chosen by hand. What this video did not have is still wished for. */
    private fun choicesNow(): PlayerChoices {
        val player = player ?: return choices
        fun chosen(type: Int) = player.trackSelectionParameters.overrides.values
            .firstOrNull { it.type == type && it.trackIndices.isNotEmpty() }
            ?.let { trackChoice(it.mediaTrackGroup.getFormat(it.trackIndices[0])) }
        return PlayerChoices(
            speed = player.playbackParameters.speed,
            audio = chosen(C.TRACK_TYPE_AUDIO) ?: choices.audio,
            subtitle = chosen(C.TRACK_TYPE_TEXT) ?: choices.subtitle,
        )
    }

    private fun trackChoice(format: Format) = TrackChoice(format.language, format.label)

    /** The tracks of the video are known: the ones like those chosen in the episode before are chosen in it. */
    private fun chooseAsBefore(tracks: Tracks) {
        if (choicesMade) return
        val player = player ?: return
        choicesMade = true
        val parameters = player.trackSelectionParameters.buildUpon()
        choices.audio?.let { wanted ->
            val audio = menuTracks(tracks, C.TRACK_TYPE_AUDIO)
            similarTrack(wanted, audio.map { (group, i) -> trackChoice(group.getTrackFormat(i)) })?.let { audio[it] }
                ?.let { (group, i) -> parameters.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)) }
        }
        // Only the very same one: else the best by language is shown already.
        choices.subtitle?.takeIf { prefs?.subtitleLanguage != "" }?.let { wanted ->
            val subtitles = menuTracks(tracks, C.TRACK_TYPE_TEXT)
            sameTrack(wanted, subtitles.map { (group, i) -> trackChoice(group.getTrackFormat(i)) })?.let { subtitles[it] }
                ?.let { (group, i) -> parameters.showSubtitle(group, i) }
        }
        val made = parameters.build()
        if (made != player.trackSelectionParameters) player.trackSelectionParameters = made
    }

    /** Anything that is touched or pressed says that somebody is watching. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        nextUp.touched()
    }

    /** What the keys of a television's controls do. */
    private val tvDoes by lazy {
        TvDoes(
            place = {
                val shown = playerView?.player
                TvPlace(shown?.currentPosition ?: 0, shown?.bufferedPosition ?: 0, shown?.duration?.takeIf { it != C.TIME_UNSET } ?: 0, shown?.playWhenReady == true, shown?.playbackParameters?.speed ?: 1f)
            },
            seekTo = { player?.seekTo(it) },
            playPause = { playerView?.player?.let { if (it.playWhenReady) it.pause() else it.play() } },
            step = { forward -> playerView?.player?.let { if (forward) it.seekForward() else it.seekBack() } },
            fit = ::nextFit,
            episodes = {
                if (!failed && !ui.inPip) {
                    ui.film.episodesOpen = true
                    hideControls()
                }
            },
            leaveEpisodes = {
                ui.film.episodesOpen = false
                placeSubtitles()
                showControls(TvKey.Episodes)
            },
            subtitles = { openMenu(PlayerMenu.SUBTITLES) },
            sound = {
                ui.film.forSpeed = false
                openMenu(PlayerMenu.SETTINGS)
            },
            speed = {
                ui.film.forSpeed = true
                openMenu(PlayerMenu.SETTINGS)
            },
            elsewhere = ::openElsewhere,
        )
    }

    private fun nextFit() {
        val fit = PictureFit.entries[(ui.film.fit.ordinal + 1) % PictureFit.entries.size]
        ui.film.fit = fit
        playerView?.resizeMode = when (fit) {
            PictureFit.Whole -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            PictureFit.Fill -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            PictureFit.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
    }

    /** What lies beside the film goes, and the subtitles have its place again. */
    private fun closePanels() {
        ui.menu = null
        if (!onTv) return
        ui.film.episodesOpen = false
        placeSubtitles()
    }

    /** Closed without a choice: the remote is back on the key that opened it. */
    private fun closeMenu() {
        val menu = ui.menu
        ui.menu = null
        ui.menuCovers = 0
        placeSubtitles()
        if (!onTv || menu == null) return
        showControls(if (menu == PlayerMenu.SUBTITLES) TvKey.Subtitles else if (ui.film.forSpeed || !ui.film.sounds) TvKey.Speed else TvKey.Sound)
    }

    private fun showControls(key: TvKey) {
        val view = playerView ?: return
        view.showController()
        ui.film.goTo(key)
    }

    /**
     * A remote's arrows and OK while no controls are shown: left and right go 10 s back and forward and on to the
     * line, the others show the controls with the focus on play/pause. OK skips the opening titles while that is offered.
     */
    private fun remoteWithoutControls(event: KeyEvent): Boolean {
        val view = playerView ?: return false
        if (!onTv || event.keyCode !in REMOTE_KEYS || !view.useController || ui.menu != null || ui.film.episodesOpen || ui.inPip || failed || !loaded || ended) return false
        if (ui.controlsVisible) return false
        // The card of the next episode has keys of its own.
        if (nextUp.state.value.card != null && (event.keyCode in OK_KEYS || event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (event.keyCode in OK_KEYS && skipIntro.fresh && skipIntro.offered) {
            skipIntro.skip()?.let { player?.seekTo(it) }
            return true
        }
        val player = view.player
        val seeks = player != null && player.isCurrentMediaItemSeekable && live?.let { !it.live || it.window } != false
        val back = seeks && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        val forward = seeks && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        if (back) player?.seekBack() else if (forward) player?.seekForward()
        showControls(if (back || forward) TvKey.Line else TvKey.Play)
        return true
    }

    /** Said at once, not at the end of the fade-out: a second Back in that moment leaves. */
    private fun hideControls() {
        playerView?.hideController()
        ui.controlsVisible = false
        placeSubtitles()
    }

    /** The "next" key of a headset or a keyboard: the controller would take it for a playlist, and there is none. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (remoteWithoutControls(event)) return true
        if (event.keyCode != KeyEvent.KEYCODE_MEDIA_NEXT || nextUp.state.value.next == null || failed || ui.live) {
            val taken = super.dispatchKeyEvent(event)
            // As long as keys are pressed the controls stay.
            if (onTv && ui.controlsVisible && event.keyCode in REMOTE_KEYS && ui.menu == null && !ui.film.episodesOpen) playerView?.showController()
            return taken
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) nextUp.next()
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(STATE_INTENT, intent)
        val paused = loaded && !failed && !ended && !pausedByStop && !waitsForScreen && player?.playWhenReady == false
        outState.putBoolean(STATE_PAUSED, paused || staysPaused)
        outState.putBoolean(STATE_OVER, ended)
        screenAndSound.chosen?.let { outState.putFloat(STATE_BRIGHTNESS, it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** The screen stays on while something plays or loads, not while it is paused, over or failed. */
    private fun updateKeepScreenOn() {
        val player = player
        val on = player != null && !failed && (player.playWhenReady || waitsForScreen) &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ------------------------------------------------------------------------------------
    // Picture-in-picture
    // ------------------------------------------------------------------------------------

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val player = player ?: return
        if (!loaded || failed || ended || !player.playWhenReady) return
        runCatching {
            val size = player.videoSize
            val w = size.width * size.pixelWidthHeightRatio
            val h = size.height.toFloat()
            // The system accepts ratios between 1:2.39 and 2.39:1.
            val ratio = if (w > 0 && h > 0) (w / h).coerceIn(0.42f, 2.38f) else 16f / 9f
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        ui.inPip = isInPictureInPictureMode
        screenAndSound.small(isInPictureInPictureMode)
        nextUp.small = isInPictureInPictureMode
        tellScreen()
        if (isInPictureInPictureMode) {
            ui.menu = null
            ui.film.episodesOpen = false
        }
        // The small window shows the video only; its play/pause button is the system's.
        playerView?.let { view ->
            view.useController = !isInPictureInPictureMode && !failed && loaded && !ended
            if (isInPictureInPictureMode) view.hideController()
        }
        placeSubtitles()
        if (!isInPictureInPictureMode) hideSystemBars()
    }

    // ------------------------------------------------------------------------------------
    // Subtitles
    // ------------------------------------------------------------------------------------

    /** The subtitle settings dialog changed something: shown at once and kept for the next video. */
    private fun setSubtitleStyle(style: SubtitleStyle) {
        ui.subtitleStyle = style
        prefs?.subtitleStyle = style
        applySubtitleStyle(style)
    }

    private fun applySubtitleStyle(style: SubtitleStyle) {
        val subtitles = playerView?.subtitleView ?: return
        subtitles.setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                if (style.background) SUBTITLE_BOX_COLOR else Color.TRANSPARENT,
                Color.TRANSPARENT,
                if (style.background) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                null,
            ),
        )
        // The size chosen here counts, not the one a subtitle file asks for.
        subtitles.setApplyEmbeddedFontSizes(false)
        subtitles.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * style.size.scale)
        subtitles.setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION + ui.subtitleHeight / 100f)
    }

    private fun setSubtitleHeight(percent: Int) {
        ui.subtitleHeight = percent
        prefs?.subtitleHeight = percent
        applySubtitleStyle(ui.subtitleStyle)
        placeSubtitles()
    }

    /** So much higher the subtitles stand just above an open menu: what is changed in it is seen on them. */
    private fun aboveMenu(subtitles: View): Float {
        val view = playerView ?: return 0f
        val picture = subtitles.parent as? View ?: return 0f
        val covered = picture.bottom - (view.height - ui.menuCovers)
        val free = subtitles.height * (SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION + ui.subtitleHeight / 100f)
        return (covered - free + 6 * resources.displayMetrics.density).coerceIn(0f, (subtitles.height * 0.92f - free).coerceAtLeast(0f))
    }

    /**
     * While the controls are shown the subtitles sit above the seek bar, not under it. The whole
     * subtitle layer is moved, so this also works for subtitles that carry their own position.
     */
    private fun placeSubtitles() {
        val subtitles = playerView?.subtitleView ?: return
        val raised = ui.controlsVisible && !ui.inPip && !failed
        val target = when {
            ui.menu == PlayerMenu.SUBTITLES && ui.menuCovers > 0 && !onTv && !ui.inPip -> -aboveMenu(subtitles)
            raised -> -(if (onTv) TV_SUBTITLE_LIFT_DP else SUBTITLE_LIFT_DP) * resources.displayMetrics.density
            else -> 0f
        }
        if (onTv) playerView?.let { besidePanel(it, panel = ui.menu != null || ui.film.episodesOpen) }
        if (subtitles.translationY != target) subtitles.animate().translationY(target).setDuration(150).start()
    }

    /**
     * Remembers what the user chose in the subtitle menu, for the next video: a track's language,
     * or "off". The choice itself is made by the controller, through the player's track
     * selection parameters.
     */
    private fun noteSubtitleChoice(parameters: TrackSelectionParameters) {
        val prefs = prefs ?: return
        val chosen = parameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.trackIndices.isNotEmpty() }
        if (chosen != null) {
            val language = chosen.mediaTrackGroup.getFormat(chosen.trackIndices[0]).language
                ?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
            // A track with no language says nothing about the next video, except "subtitles on".
            if (language != null) {
                prefs.subtitleLanguage = language
            } else if (prefs.subtitleLanguage == "") {
                prefs.subtitleLanguage = null
            }
        } else if (parameters.ignoredTextSelectionFlags and C.SELECTION_FLAG_DEFAULT != 0) {
            // "None" in the menu.
            prefs.subtitleLanguage = ""
        }
    }

    // ------------------------------------------------------------------------------------
    // Menus: subtitles, audio track, speed
    // ------------------------------------------------------------------------------------

    /** The subtitle tracks the open menu lists, by [MenuChoice.id]: (track group, track index). */
    private var menuSubtitles: List<Pair<Tracks.Group, Int>> = emptyList()

    /** The [lateSubtitles] it lists after them: their ids go on from there. */
    private var menuLateSubtitles: List<MediaItem.SubtitleConfiguration> = emptyList()
    private var menuAudio: List<Pair<Tracks.Group, Int>> = emptyList()
    private val trackNames by lazy { DefaultTrackNameProvider(resources) }

    private fun openMenu(menu: PlayerMenu) {
        val player = player ?: return
        if (failed || ui.inPip) return
        ui.menuContent = menuContent(player)
        ui.menu = menu
        if (onTv) hideControls() else playerView?.hideController()
    }

    /** What an open menu lists has changed. (A television's closes with each choice.) */
    private fun refreshMenu() {
        if (ui.menu != null && !onTv) player?.let { ui.menuContent = menuContent(it) }
    }

    /** The tracks of [type] a menu can offer: supported, and not forced (those are always shown). */
    private fun menuTracks(tracks: Tracks, type: Int): List<Pair<Tracks.Group, Int>> {
        val out = ArrayList<Pair<Tracks.Group, Int>>()
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                if (group.getTrackFormat(i).selectionFlags and C.SELECTION_FLAG_FORCED != 0) continue
                out += group to i
            }
        }
        return out
    }

    private fun menuContent(player: ExoPlayer): PlayerMenuContent {
        val tracks = player.currentTracks
        val parameters = player.trackSelectionParameters

        val subtitles = menuTracks(tracks, C.TRACK_TYPE_TEXT)
        menuSubtitles = subtitles
        val subtitleOn = subtitles.any { (group, i) -> group.isTrackSelected(i) }
        // Each line by its language and where it comes from (the controller would call every
        // addon file "<Language>, Supplementary"), the preferred languages first.
        // After them the files that came too late to be opened with the video ([chooseSubtitle]).
        val late = lateSubtitles
        menuLateSubtitles = late
        val infos = subtitles.map { (group, i) -> subtitleInfo(group.getTrackFormat(i)) } + late.map { subtitleInfo(it) }
        val subtitleChoices = listOf(MenuChoice(-1, "Off", null, !subtitleOn)) +
            subtitleMenu(infos, preferredSubtitleLanguages()).map { line ->
                val selected = subtitles.getOrNull(line.index)?.let { (group, i) -> group.isTrackSelected(i) } ?: false
                MenuChoice(line.index, line.title, line.detail, selected)
            }

        val audio = menuTracks(tracks, C.TRACK_TYPE_AUDIO)
        menuAudio = audio
        val chosenAudio = audio.any { (group, _) -> parameters.overrides.containsKey(group.mediaTrackGroup) }
        val playing = audio.firstOrNull { (group, i) -> group.isTrackSelected(i) }?.let { (group, i) -> trackNames.getTrackName(group.getTrackFormat(i)) }
        val audioChoices = if (audio.size < 2) {
            emptyList()
        } else {
            // Tracks that read the same ("English, Stereo" twice: a dub and the original, or a
            // commentary without its flag) are told apart by their place.
            val names = audio.map { (group, i) -> trackNames.getTrackName(group.getTrackFormat(i)) }
            val counts = names.groupingBy { it }.eachCount()
            val seen = HashMap<String, Int>()
            listOf(MenuChoice(-1, "Auto", playing, !chosenAudio)) +
                audio.mapIndexed { id, (group, i) ->
                    val name = names[id]
                    val total = counts[name] ?: 1
                    val n = (seen[name] ?: 0) + 1
                    seen[name] = n
                    MenuChoice(id, name, if (total > 1) "Track $n of $total" else null, chosenAudio && group.isTrackSelected(i))
                }
        }
        val shown = subtitles.indexOfFirst { (group, i) -> group.isTrackSelected(i) }
        return PlayerMenuContent(
            subtitles = subtitleChoices, audio = if (onTv) audioChoices else soundLines(audio.mapIndexed(::soundTrack), audio.indexOfFirst { (group, i) -> group.isTrackSelected(i) }),
            speeds = if (ui.live) emptyList() else SPEEDS, speed = player.playbackParameters.speed,
            languages = if (onTv) emptyList() else subtitleGroups(infos.mapIndexed { id, info -> PlayerTrack(id, info.languageName.orEmpty(), info = info) }, listOfNotNull(prefs?.subtitleLanguage) + downloadLanguages() + preferredSubtitleLanguages()).byNativeName(), subtitle = shown,
        )
    }

    private fun soundTrack(id: Int, track: Pair<Tracks.Group, Int>): SoundTrack = track.first.getTrackFormat(track.second).let { format ->
        SoundTrack(id, format.language?.takeIf { it != C.LANGUAGE_UNDETERMINED }, format.label, format.channelCount.coerceAtLeast(0), soundFormat(format.sampleMimeType))
    }

    /** The languages the subtitle menu lists first: the one chosen last, then the device's, then English. */
    private fun preferredSubtitleLanguages(): List<String> =
        (listOfNotNull(prefs?.subtitleLanguage?.takeIf { it.isNotEmpty() }) + deviceLanguages(this)).map(Util::normalizeLanguageCode)

    /**
     * What the subtitle menu says about a track. A subtitle addon's file ([addonSubtitles]: its
     * id starts with "addon:", its label is the addon's name) is told from a track inside the
     * video by that.
     */
    private fun subtitleInfo(format: Format): SubtitleTrackInfo = subtitleInfo(
        format.language, format.label,
        fromAddon = format.id?.contains("addon:") == true || format.roleFlags and C.ROLE_FLAG_SUPPLEMENTARY != 0,
        // (Text that was unpacked on the way says so, and what it was before.)
        type = if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) format.codecs else format.sampleMimeType,
        hearing = format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0,
    )

    private fun subtitleInfo(file: MediaItem.SubtitleConfiguration): SubtitleTrackInfo = subtitleInfo(file.language, file.label, fromAddon = true, type = file.mimeType)

    private fun subtitleInfo(language: String?, label: String?, fromAddon: Boolean, type: String?, hearing: Boolean = false): SubtitleTrackInfo {
        val code = language?.trim()?.takeIf { it.isNotEmpty() && it != C.LANGUAGE_UNDETERMINED }
        val normalized = code?.let(Util::normalizeLanguageCode)
        val name = normalized?.let { lang ->
            val display = Locale.forLanguageTag(lang).getDisplayName(Locale.getDefault())
            (display.takeIf { it.isNotBlank() && !it.equals(lang, ignoreCase = true) } ?: languageName(code) ?: code)
                .replaceFirstChar { it.titlecase(Locale.getDefault()) }
        }
        return SubtitleTrackInfo(
            language = normalized,
            languageName = name,
            // (An addon's own name for the file stands before the addon's: [addonSubtitles].)
            label = if (fromAddon) label?.substringBeforeLast(LABEL_AND_ADDON, "")?.ifBlank { null } else label,
            addon = if (fromAddon) label?.substringAfterLast(LABEL_AND_ADDON)?.takeIf { it.isNotBlank() } ?: "Subtitle addon" else null,
            kind = subtitleKind(label) ?: if (hearing) SubtitleKind.Hearing else null,
            format = subtitleFormat(type),
        )
    }

    /** A line of the subtitle menu: -1 is "Off" (only forced subtitles are shown). */
    private fun chooseSubtitle(id: Int) {
        chosenInMenu { it.copy(subtitle = id) }
        val player = player ?: return
        menuLateSubtitles.getOrNull(id - menuSubtitles.size)?.let { file ->
            // Remembered as any other choice ([noteSubtitleChoice] sees it when it is made below).
            if (file in lateSubtitles) reopenWithLateSubtitles(file.id)
            return
        }
        val parameters = player.trackSelectionParameters.buildUpon()
        val track = menuSubtitles.getOrNull(id)
        if (track == null) {
            choices = choices.copy(subtitle = null)
            // What the controller's own "None" sets: [noteSubtitleChoice] knows it by this.
            parameters.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_FORCED.inv())
                .setPreferredTextLanguage(null)
                .setPreferredTextRoleFlags(0)
        } else {
            parameters.showSubtitle(track.first, track.second)
        }
        player.trackSelectionParameters = parameters.build()
    }

    /** A line of the audio menu: -1 is "Auto" (the device's languages first). */
    private fun chooseAudio(id: Int) {
        chosenInMenu { menu -> menu.copy(audio = menu.audio.map { it.copy(selected = it.id == id) }) }
        val player = player ?: return
        val parameters = player.trackSelectionParameters.buildUpon()
        val track = menuAudio.getOrNull(id)
        if (track == null) {
            choices = choices.copy(audio = null)
            parameters.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        } else {
            parameters.setOverrideForType(TrackSelectionOverride(track.first.mediaTrackGroup, track.second))
        }
        player.trackSelectionParameters = parameters.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build()
    }

    /** It is heard at once, and kept for what the sound goes to. */
    private fun setSoundDelay(ms: Int) {
        ui.delaySound(ms)
        prefs?.keepSoundDelay(soundOutput.name, ms)
    }

    private val soundOutput by lazy { SoundOutput(this) { output -> ui.delaySound(prefs?.soundDelay(output) ?: 0) } }

    private fun chooseSpeed(speed: Float) {
        chosenInMenu { it.copy(speed = speed) }
        player?.setPlaybackSpeed(speed)
    }

    /** A television's menu closes with a choice. That of a phone shows it at once, and closes by itself where it is done with it. */
    private fun chosenInMenu(shows: (PlayerMenuContent) -> PlayerMenuContent) {
        if (onTv) {
            ui.menu = null
            placeSubtitles()
        } else {
            ui.menuContent = shows(ui.menuContent)
        }
    }

    // ------------------------------------------------------------------------------------
    // Error screen
    // ------------------------------------------------------------------------------------

    /**
     * "Try again" on the error screen. A stream's link is asked for anew (the old one can have
     * expired), then a fresh player takes over, starting where this one stopped.
     */
    /** [paused]: it stays paused then. */
    private fun retry(paused: Boolean = false) {
        val request = request ?: return
        if (!failed || retrying || localFile || isFinishing) return
        retrying = true
        val message = ui.error
        ui.error = null
        ui.waiting = true
        ui.pictured = false
        // Where it stopped, if it had played; else the saved position, as at the first start.
        val startMs = lastPositionMs.takeIf { started && it > 0 && !ui.live }
        val app = applicationContext
        lifecycleScope.launch {
            val fresh = try {
                // (The app was closed in between: the address of a torrent is gone with it, a link can have
                // expired since. The stream is still known, if it had played.)
                val stream = request.stream ?: withContext(Dispatchers.IO) { CoreProvider.get().lastStream(request.metaId, request.videoId) }
                    // (Not a torrent in the place of a link: that is asked about first on mobile data.)
                    ?.takeIf { torrent || !Torrents.gate.fetches(it) }
                if (stream == null) {
                    request
                } else {
                    val now = withContext(Dispatchers.IO) { CoreProvider.get().freshStream(stream) }
                    val playable = linkOf(now)
                    request.copy(url = playable.url, headers = playable.headers, stream = now)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Log.w(TAG, "player: no fresh link for the retry (${t.javaClass.simpleName})")
                retrying = false
                ui.waiting = false
                ui.error = when {
                    !Connectivity.isOnline(app) -> OFFLINE_MESSAGE
                    t is CoreException -> t.userMessage()
                    else -> message
                }
                return@launch
            }
            // Left meanwhile: no player may open from the background. The message comes back.
            if (isFinishing || !foreground) {
                if (fresh.url != request.url) releaseTorrent(fresh.url)
                retrying = false
                ui.waiting = false
                ui.error = message
                return@launch
            }
            CarriedChoices.keepFor(fresh.metaId, fresh.videoId, choicesNow())
            release() // one player at a time
            giveBackTorrent()
            startActivity(PlayerIntents.intent(this@PlayerActivity, fresh, startMs).apply {
                if (paused) putExtra(STATE_PAUSED, true)
                screenAndSound.chosen?.let { putExtra(STATE_BRIGHTNESS, it) }
            })
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    /** "Other streams" on the error screen: back to the app, which opens its streams sheet for this video. */
    private fun otherStreams() {
        request?.let(PlayerLauncher::requestOtherStreams)
        finish()
    }

    /** "Open in another app": it goes on where this player is, which closes. */
    private fun openElsewhere() {
        val request = request ?: return
        notePosition()
        val startMs = if (ui.live) 0 else lastPositionMs.takeIf { started }
        noLongerWaits()
        player?.pause()
        closePanels()
        lifecycleScope.launch {
            val problem = try {
                OtherPlayer.open(request, startMs)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                t.userMessage()
            }
            if (problem != null) Toast.makeText(this@PlayerActivity, problem, Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------------------------
    // Player events (main thread)
    // ------------------------------------------------------------------------------------

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> {
                    // (It had all there is already, or the screen was just about to change.)
                    if (screen?.holds == true) player?.let(::waitForScreen)
                    onReady()
                }
                Player.STATE_ENDED -> onEnded()
            }
            updateSpinner()
            updateKeepScreenOn()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            ui.film.playing = playWhenReady || waitsForScreen
            val player = player ?: return
            if (playWhenReady && (failed || !foreground)) {
                // A media button while nobody sees the player: nothing plays behind the scenes.
                player.playWhenReady = false
                return
            }
            if (playWhenReady && screen?.holds == true && player.playbackState == Player.STATE_READY) {
                // A key, while the screen changes. For who pressed it the film was playing if it only waits: then it is to stop.
                if (noLongerWaits()) player.playWhenReady = false else waitForScreen(player)
                return
            }
            updateKeepScreenOn()
            if (playWhenReady || waitsForScreen || !started || ended || failed || stoppedReported) return
            // At the end the player stops on the last frame: that is ENDED, not PAUSED.
            if (player.playbackState == Player.STATE_ENDED) return
            report(PlaybackEvent.PAUSED)
        }

        override fun onPlayerError(error: PlaybackException) = onError(error)

        override fun onTracksChanged(tracks: Tracks) {
            if (failed || ended || tracks.isEmpty) return
            chooseAfterReopening(tracks)
            chooseAsBefore(tracks)
            refreshMenu()
            val chapters = chaptersOf(tracks)
            nextUp.onChapters(chapters)
            skipIntro.onChapters(chapters)
            showLiveControls()
            // What the track selector made of it: a track above the device's stated limits is still tried.
            val playing = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) || tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
            val hasPictureOrSound = tracks.containsType(C.TRACK_TYPE_VIDEO) || tracks.containsType(C.TRACK_TYPE_AUDIO)
            if (hasPictureOrSound && !playing) {
                // Neither the picture nor the sound can be decoded: the player would "play" nothing.
                Log.w(TAG, "player: no track of this video can be decoded on this device")
                fail("This device cannot play this format.")
            }
            if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && playing) {
                Log.w(TAG, "player: the picture of this video cannot be decoded on this device")
                val tooLarge = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.getTrackFormat(0).let { film -> !fitsTheProcessor(this@PlayerActivity, film.width, film.height) } }
                fail(if (tooLarge) tooLargeMessage(onTv) else "This device cannot show the picture of this video.")
            }
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) = noteSubtitleChoice(parameters)
    }

    /** Not while the video is being opened: the screen shows its own spinner then ([PlayerUiState.waiting]). */
    private val showSpinner = Runnable {
        if (!ui.waiting) {
            playerView?.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            ui.buffering = true
        }
    }

    /**
     * The view's spinner is for a buffering that lasts: a jump back to what is still in memory
     * takes a moment too (decoding from the key frame), and the spinner would only flash.
     */
    private fun updateSpinner() {
        main.removeCallbacks(showSpinner)
        if (player?.playbackState == Player.STATE_BUFFERING) {
            main.postDelayed(showSpinner, SPINNER_DELAY_MS)
        } else {
            playerView?.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            ui.buffering = false
        }
    }

    /** The video is ready to play (also again after each buffering or seek). */
    private fun onReady() {
        if (player == null || failed) return
        // Not seen yet and the user is away: nothing has started. STARTED and the remembered
        // stream are for a video that is shown; onStart comes back here.
        if (!foreground && !started) return
        if (restartIfResumedAtTheEnd()) return
        if (goesOnAsSound()) return
        if (!started) player?.let(::watchPictures)
        if (ended) {
            // Played again after its end (a headset's play button) while a question was on screen.
            ended = false
            playerView?.useController = !ui.inPip
            nextUp.onReplay()
        }
        loaded = true
        wasLetGo = false
        if (ui.waiting) {
            // The first picture is there: the controls take over from the spinner.
            ui.waiting = false
            playerView?.let { view ->
                view.useController = !ui.inPip
                // The controller may or may not be up now (it reports only changes): the subtitles
                // and the title bar go by what it really shows.
                ui.controlsVisible = view.isControllerFullyVisible
                placeSubtitles()
            }
        }
        notePosition()
        if (!started) {
            started = true
            report(PlaybackEvent.STARTED)
        }
        rememberStream()
        takeLateSubtitles()
        if (blamedDecoders.isNotEmpty()) {
            // The video plays with another decoder: it was the decoder, not the video, or the two
            // together. It is not tried on this video again; on other videos it is left out once
            // that happened with two videos ([DecoderBans]).
            request?.let { request -> blamedDecoders.forEach { decoderBans.blame(it, videoKey(request)) } }
            blamedDecoders.clear()
        }
    }

    /**
     * Notes the stream as this video's last one (what Resume starts with). Only now that it is
     * ready to play: a link that does not load must not replace a good one. Of what is live only
     * a channel on a TV is noted: there "Watch" starts it at once, in the format it was left in.
     */
    private fun rememberStream() {
        if (remembered) return
        val request = request ?: return
        if (ui.live && !(Platform.current.isTv && Kinds.isOnAir(request.kind))) return
        val stream = request.stream ?: return
        remembered = true
        val app = applicationContext
        AppStartup.appScope.launch(Dispatchers.IO) {
            try {
                CoreProvider.get().rememberStream(stream)
            } catch (t: Throwable) {
                Log.w(TAG, "player: the stream was not remembered (${t.javaClass.simpleName})")
            }
        }
    }

    /**
     * The player has nothing more to play. That is the end of the video only if it got there: a
     * link that gave a few bytes or a file that stops half way also end like this, and those
     * must show a message instead of closing the player as if the film was over.
     */
    private fun onEnded() {
        if (ended || failed) return
        val player = player ?: return
        if (live?.onEnded() == true) return
        if (restartIfResumedAtTheEnd()) return
        if (!started) {
            // It ended before it was ever ready (nothing playable in it).
            Log.w(TAG, "player: the stream ended before it was ready")
            fail("This stream could not be played.")
            return
        }
        notePosition()
        val durationMs = lastDurationMs
        val positionMs = player.currentPosition.coerceAtLeast(0)
        val reachedEnd = if (durationMs > 0) {
            // Close to the end, measured by the length: a 20 s clip that stops at 0 s has not ended.
            val tolerance = endTolerance(durationMs)
            positionMs > 0 && positionMs >= durationMs - tolerance
        } else {
            // No known length (a live stream): an end after a while is an end.
            positionMs >= UNKNOWN_LENGTH_MIN_PLAYED_MS
        }
        if (reachedEnd) {
            goOnOrClose()
            return
        }
        Log.w(TAG, "player: the stream ended early (lengthKnown=${durationMs > 0}, playedSecs=${positionMs / 1000})")
        fail(
            if (durationMs > 0 && positionMs > 0) {
                "Playback stopped before the end."
            } else {
                "This stream could not be played."
            },
        )
    }

    /**
     * The saved position belongs to the video, not to this file: another stream of the same
     * film can be shorter (another cut, or a sample the addon picked). Opened at or past its
     * end, the player would be "at the end" at once, and that must not count as having watched
     * the film: it starts at the beginning instead. Checked once, when the length is known.
     * True if the player was sent back to the start.
     */
    private fun restartIfResumedAtTheEnd(): Boolean {
        val player = player ?: return false
        if (resumeChecked) return false
        val durationMs = player.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 0) return false
        resumeChecked = true
        if (resumedAtMs <= 0 || resumedAtMs < durationMs - endTolerance(durationMs)) return false
        Log.w(TAG, "player: the saved position is past the end of this video, starting at the beginning")
        player.seekTo(0)
        return true
    }

    private fun onError(error: PlaybackException) {
        if (player == null || ended || failed || isFinishing) return
        notePosition()
        // The code's name only ("ERROR_CODE_IO_BAD_HTTP_STATUS"): the exception's own text can hold the link.
        Log.w(TAG, "player: playback failed (${error.errorCodeName}, started=$started)")
        if (error.isPlaceholderClip()) {
            // An addon's placeholder clip ("your file is being downloaded") in the place of
            // the video. It is a real video: played, its end would be reported as the end of the
            // film and the saved position would be lost. Nothing of it was read; a message is
            // shown instead, and nothing is reported or remembered.
            Log.w(TAG, "player: the addon sent a placeholder clip, not the video")
            fail(PLACEHOLDER_MESSAGE)
            return
        }
        if (live?.onError(error) == true || lookInside(error)) return
        if (started && !ui.live && failedAtTheEnd(lastPositionMs, lastDurationMs)) {
            // A fault in the last seconds: the video is over.
            goOnOrClose()
            return
        }
        if (retryAfterScreen(error) || retryDecoded(error) || retryWithAnotherDecoder(error)) return
        // The codes of a network error say "server" and "link": a torrent has neither.
        val notSent = torrent && error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        val paused = player?.playWhenReady == false && !pausedByStop && !waitsForScreen
        // A live stream was opened again and again before this.
        val lost = ui.live && started && error.errorCode < PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
        fail(if (notSent) torrentErrorMessage(started) else if (lost) LIVE_LOST_MESSAGE else if (isTooLarge(error)) tooLargeMessage(onTv) else streamErrorMessage(error.errorCode, started))
        // The system had closed the app in the background, and the torrent's address went with it:
        // a new one is asked for, once. On mobile data only as "Try again", by hand.
        val addressGone = torrent && restored && !started && error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        if (addressGone && (Torrents.gate.prefs.value.mobileData || !Connectivity.isMetered(this))) {
            restored = false
            retry(paused)
        }
        // It had played until it was let go, and its link has run out since: a new one is asked for, once.
        val linkGone = wasLetGo && error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        if (linkGone && Connectivity.isOnline(this)) {
            wasLetGo = false
            retry(paused)
        }
    }

    /**
     * Not a video by its first bytes: it can be a playlist whose address and content type do not
     * say so. Looked at once more, and opened as what it is. True: that is under way.
     */
    private fun lookInside(error: PlaybackException): Boolean {
        val request = request ?: return false
        if (error.errorCode != PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || started || localFile || torrent || looks >= MAX_LOOKS) return false
        looks++
        val player = player
        val uri = reopening?.uri ?: Uri.parse(request.url)
        loading = lifecycleScope.launch {
            val found = lookInside(uri, sanitizeHeaders(request.headers), OpenedStream(Uri.parse(request.url), null))
            if (player == null || this@PlayerActivity.player !== player || failed) return@launch
            if (found == null) {
                fail(streamErrorMessage(error.errorCode, started = false))
                return@launch
            }
            reopening = found
            player.setMediaItem(mediaItem(request, subtitleFiles), /* resetPosition = */ false)
            if (foreground) openVideo(player) else pendingPrepare = true
        }
        return true
    }

    // ------------------------------------------------------------------------------------
    // Live
    // ------------------------------------------------------------------------------------

    private val liveOwner = object : LiveKeeper.Owner {
        override fun onLive(signs: LiveSigns) {
            ui.live = true
            // Nothing of a film applies: no place to resume at, nothing to follow, no end.
            nextUp.stop()
            sessionPlayer?.hasNext = false
            lastPositionMs = 0
            lastDurationMs = 0
            if (resumedAtMs > 0) player?.seekToDefaultPosition()
            resumedAtMs = 0
            resumeChecked = true
            if (choices.speed != 1f) player?.setPlaybackSpeed(1f)
            playerView?.let { view ->
                // While it is opened anew the last picture stays, and the controls do not come up.
                view.setKeepContentOnPlayerReset(true)
                view.controllerAutoShow = false
            }
            onLiveChanged()
        }

        override fun onLiveChanged() {
            val live = live ?: return
            ui.behindLive = live.behind
            ui.reconnecting = live.reconnecting
            showLiveControls()
        }

        override fun onLiveLost(over: Boolean) = fail(if (over) "This broadcast is over." else LIVE_LOST_MESSAGE)
    }

    /** The seek bar and the 10 s buttons: not for a live stream, unless it can be wound back. Its times say nothing. */
    private fun showLiveControls() {
        val view = playerView ?: return
        val seeks = !ui.live || live?.window == true
        view.setShowRewindButton(seeks)
        view.setShowFastForwardButton(seeks)
        view.findViewById<View>(androidx.media3.ui.R.id.exo_progress)?.visibility = if (seeks) View.VISIBLE else View.INVISIBLE
        view.findViewById<View>(androidx.media3.ui.R.id.exo_time)?.visibility = if (ui.live) View.GONE else View.VISIBLE
        if (onTv) {
            ui.unseekable = !seeks
            player?.currentTracks?.let(::noteTracks)
        }
        audioButton?.visibility = if (player?.let { menuTracks(it.currentTracks, C.TRACK_TYPE_AUDIO).isNotEmpty() } == true) View.VISIBLE else View.GONE
        // Its menu has the speed and "Open in another app": it can have none of them.
        val settings = !ui.live || request?.let(OtherPlayer::labelFor) != null
        view.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = if (settings) View.VISIBLE else View.GONE
    }

    private fun noteTracks(tracks: Tracks) {
        ui.film.sounds = menuTracks(tracks, C.TRACK_TYPE_AUDIO).isNotEmpty()
        ui.film.subtitlesOn = menuTracks(tracks, C.TRACK_TYPE_TEXT).any { (group, i) -> group.isTrackSelected(i) }
    }

    /** There is no picture: it goes on as sound, also when the app is left. True: this player closes. */
    private fun goesOnAsSound(): Boolean {
        val player = player ?: return false
        val request = request ?: return false
        if (started) return false
        val sound = player.currentTracks.let { it.containsType(C.TRACK_TYPE_AUDIO) && !it.containsType(C.TRACK_TYPE_VIDEO) }
        LiveTitles.shared.saw(request.metaId, live = ui.live, sound = sound)
        val listening = Platform.current.listening ?: return false
        if (!sound || !continuesAsSound(request, ui.live)) return false
        player.playWhenReady = false
        listening.play(request)
        finish()
        return true
    }

    /** The chip has failed on a picture that the processor has no memory for: nothing else is left to try. */
    private fun isTooLarge(error: PlaybackException): Boolean {
        val film = (error as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat ?: return false
        return MimeTypes.isVideo(film.sampleMimeType) && !fitsTheProcessor(this, film.width, film.height)
    }

    /**
     * A device decoder took the video (or the sound) and then failed on it. That says little
     * about the video: hardware decoders refuse streams that a software decoder plays (seen with
     * the emulator's H.264 decoder, which fails on the first buffer of some files). So the
     * decoder is left out for the rest of this video and the player opens it again where it
     * was: the device's next decoder takes it, or FFmpeg. True if that was done.
     *
     * A decoder that fails to start is not this case: the player itself goes on to the next one.
     */
    private fun retryWithAnotherDecoder(error: PlaybackException): Boolean {
        val player = player ?: return false
        var cause: Throwable? = error.cause
        var name: String? = null
        var depth = 0
        while (cause != null && name == null && depth++ < 6) {
            name = when (cause) {
                is MediaCodecDecoderException -> cause.codecInfo?.name
                is MediaCodecRenderer.DecoderInitializationException -> cause.codecInfo?.name
                else -> null
            }
            cause = cause.cause
        }
        // One that played well until here met a damaged piece, or the system took it away for another app: nothing is wrong
        // with it. It goes on, unless it fails at the same place again. (What comes after a chip is a slide show for a large film.)
        val at = player.currentPosition
        val taken = error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
        if ((taken || started && name != null) && hiccups < MAX_HICCUPS && hiccupAtMs.let { it == null || abs(at - it) > SAME_PLACE_MS }) {
            hiccups++
            hiccupAtMs = at
            Log.w(TAG, "player: the decoder stopped, it is started again")
            if (foreground) player.prepare() else pendingPrepare = true
            return true
        }
        if (taken || name == null || isTooLarge(error) || decoderRetries >= MAX_FAILED_DECODERS || !failedDecoders.add(name)) return false
        decoderRetries++
        // Only a decoder that never showed a picture of this video is a candidate for being left
        // out of later videos: one that fails in the middle may have met a damaged piece. And one
        // that did not even start with it can still be right for a smaller one.
        if (!started && error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) blamedDecoders += name
        Log.w(TAG, "player: the decoder $name failed on this video, opening it with another one")
        if (foreground) player.prepare() else pendingPrepare = true
        return true
    }

    /**
     * Which decoders play the video, and how long it took to show its first picture. Decoder
     * names only ("c2.android.avc.decoder", "ffmpegaudio"): nothing of the stream is in them.
     */
    private val decoderLog = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Log.i(TAG, "player: video decoder $decoderName")
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Log.i(TAG, "player: audio decoder $decoderName")
        }

        /** (With much loaded ahead the decoder or the screen was late, with nothing the source.) */
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            Log.i(TAG, "player: $droppedFrames pictures left out in $elapsedMs ms, ${eventTime.totalBufferedDurationMs} ms loaded ahead")
        }

        override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) hasJumped = true
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            // (Until its first picture is there that one is waited for.)
            if (state == Player.STATE_BUFFERING && openedAtMs == 0L) {
                waitsSinceMs = SystemClock.elapsedRealtime()
            } else if (state != Player.STATE_BUFFERING) {
                if (waitsSinceMs > 0) Log.i(TAG, "player: ${if (hasJumped) "after a jump" else "nothing was loaded, and"} the film waited ${SystemClock.elapsedRealtime() - waitsSinceMs} ms")
                waitsSinceMs = 0
                hasJumped = false
            }
        }

        override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            Log.i(TAG, "player: the sound ran out, ${eventTime.totalBufferedDurationMs} ms loaded ahead")
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (ui.waiting && screen?.holds != true && request?.let { Kinds.hasLogo(it.kind) } == true) ui.pictured = true
            if (openedAtMs <= 0) return
            Log.i(TAG, "player: first picture ${SystemClock.elapsedRealtime() - openedAtMs} ms after the video was opened")
            openedAtMs = 0
        }
    }

    /**
     * Shows a message in place of the video and keeps the saved position. A stream gets "Try
     * again" and "Other streams" next to Close; with no connection the message says so.
     * `message` is the text for a stream; a downloaded file gets its own.
     */
    private fun fail(message: String) {
        if (failed) return
        showError(
            when {
                localFile -> "This file could not be played. Download it again."
                !Connectivity.isOnline(this) -> OFFLINE_MESSAGE
                else -> message
            },
            canRetry = !localFile,
        )
    }

    private fun showError(message: String, canRetry: Boolean) {
        if (failed) return
        notePosition()
        failed = true
        linking?.cancel()
        // STOPPED once, with the position it reached; nothing is reported after it.
        if (started && !stoppedReported) {
            stoppedReported = true
            report(PlaybackEvent.STOPPED)
        }
        // Nothing may go on (or start) behind the message: no loading, no sound, no media button.
        pausedByStop = false
        noLongerWaits()
        closeSession()
        player?.let { player ->
            runCatching {
                player.playWhenReady = false
                player.stop()
            }
        }
        tellScreen()
        playerView?.let { view ->
            view.hideController()
            view.useController = false
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui.waiting = false
        ui.buffering = false
        ui.controlsVisible = false
        closePanels()
        ui.error = request?.let { HomeNetwork.explained(message, it.url) } ?: message
        ui.canRetry = canRetry
    }

    // ------------------------------------------------------------------------------------
    // Progress reports
    // ------------------------------------------------------------------------------------

    /** Keeps the position and the length for the time the player can no longer tell them. */
    private fun notePosition() {
        val player = player ?: return
        runCatching {
            val duration = player.duration
            if (duration != C.TIME_UNSET && duration > 0) lastDurationMs = duration
            lastPositionMs = player.currentPosition.coerceAtLeast(0)
        }
    }

    private fun report(event: PlaybackEvent) {
        val request = request ?: return
        if (ui.live) return // no place to come back to
        // The exact position if the player can still tell, else the last one seen.
        notePosition()
        val positionMs = lastPositionMs
        val durationMs = lastDurationMs
        if (durationMs <= 0) return // nothing known yet: do not overwrite a saved position with 0
        val report = ProgressReport(
            kind = request.kind,
            metaId = request.metaId,
            videoId = request.videoId,
            name = request.title,
            poster = request.poster,
            season = request.season,
            episode = request.episode,
            positionMs = if (event == PlaybackEvent.ENDED) durationMs else positionMs.coerceIn(0, durationMs),
            durationMs = durationMs,
            event = event,
        )
        ProgressReports.send(applicationContext, report)
    }

    companion object {
        private const val TAG = "StreamDL"

        /** Saved with the activity: the intent of the episode that plays ([switchTo]). */
        private const val STATE_INTENT = "dev.streamdl.app.player.INTENT"

        /** Saved as well: the user had paused it. */
        private const val STATE_PAUSED = "dev.streamdl.app.player.PAUSED"
        private const val STATE_BRIGHTNESS = "dev.streamdl.app.player.BRIGHTNESS"

        /** Saved as well: the video had been played to its end. */
        private const val STATE_OVER = "dev.streamdl.app.player.OVER"

        /** How often [nextUp] hears where the video is. */
        private const val NEXT_UP_TICK_MS = 500L

        /** So near its end it is loaded to its end. */
        private const val LOADED_MS = 1_000L

        /** The next episode, asked for ahead, waits so long for the end of this one, or for somebody who paused it there. */
        private const val NEXT_KEPT_MS = 10 * 60_000L

        /**
         * The video does not wait longer than this for the subtitle addons (they get 4 s from
         * the core, `SUBTITLES_TIMEOUT` in stremio/mod.rs, and are most often asked well before
         * the player opens). A stream takes a moment to open anyway; a downloaded file does not.
         */
        private const val STREAM_SUBTITLES_WAIT_MS = 700L

        /** So much of what was seen before is shown again when a film is opened where it was left, and when it is only opened anew. */
        private const val RESUME_BACK_MS = 5_000L
        private const val REOPEN_BACK_MS = 2_000L

        /** The speeds of the settings menu (the controller's own list). */
        private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

        /** A buffering shorter than this shows no spinner. */
        private const val SPINNER_DELAY_MS = 500L

        /** The controls go away after this long without a touch. */
        private const val CONTROLS_HIDE_MS = 5_000
        private const val TV_CONTROLS_HIDE_MS = 4_000

        private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

        private val REMOTE_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        )

        /** The controller's bottom bar and seek bar, which the subtitles must clear. */
        private const val SUBTITLE_LIFT_DP = 84

        /** Above the name of the film. */
        private const val TV_SUBTITLE_LIFT_DP = 200

        /** The dark box behind subtitles, if the user wants one. */
        private const val SUBTITLE_BOX_COLOR = 0xB3000000.toInt()

        /** How long a live stream that broke off is opened anew by itself. */
        private const val LIVE_RETRY_MS = 90_000L

        /** A playlist can name another one, no more. */
        private const val MAX_LOOKS = 2

        /** After this many decoders failed on one video, the next failure is shown. */
        private const val MAX_FAILED_DECODERS = 4
        private const val MAX_HICCUPS = 10

        /** For a shorter video the screen stays as it is ([FilmExtractors] has the same rule). */
        private const val SHORT_MS = 10 * 60_000L

        /** So long after the screen has changed a fault of the sound still counts as one of the change. */
        private const val SCREEN_SOUND_MS = 5_000L
        private const val SAME_PLACE_MS = 10_000L

        private const val PLACEHOLDER_MESSAGE =
            "The video is not ready yet. Try again in a few minutes."

        /** A torrent plays on without Wi-Fi for this long before it is asked about. */
        private const val WIFI_GONE_MS = 10_000L

        /** A live channel that was left goes on loading for this long. */
        private const val LIVE_KEPT_MS = 20_000L

        /** A film that was left on a television keeps all it has for this long. */
        private const val FILM_KEPT_MS = 90_000L

        private const val MOBILE_DATA_MESSAGE =
            "The Wi-Fi is gone. \"Try again\" uses mobile data."

        private const val LIVE_LOST_MESSAGE = "The live stream broke off."

        private const val NO_PLAYER_MESSAGE = "The video player could not be started on this device."

        private const val OFFLINE_MESSAGE = "You are offline."

        /** With no known length, an end before this much was played is a failed stream. */
        private const val UNKNOWN_LENGTH_MIN_PLAYED_MS = 60_000L

        /**
         * Device decoders that failed on a video which then played with another decoder, and
         * the videos it happened with. Until the process ends.
         */
        private val decoderBans = DecoderBans()

        /** What [decoderBans] knows a video by. It can be a link: never logged. */
        private fun videoKey(request: PlayRequest): String =
            if (request.metaId.isNotBlank() || request.videoId.isNotBlank()) "${request.metaId}|${request.videoId}" else request.url

        @Volatile
        private var current: WeakReference<PlayerActivity>? = null

        /** Closes a player that is still alive (main thread). */
        internal fun closeCurrent() {
            val activity = current?.get() ?: return
            current = null
            if (Looper.myLooper() == Looper.getMainLooper()) activity.closeNow() else activity.main.post { activity.closeNow() }
        }
    }
}
