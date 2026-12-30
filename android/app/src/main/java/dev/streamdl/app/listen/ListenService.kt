package dev.streamdl.app.listen

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.streamdl.app.bridge.PlaybackEvent
import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.data.Connectivity
import dev.streamdl.app.live.LiveSigns
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.Song
import dev.streamdl.app.live.songOf
import dev.streamdl.app.platform.SharedPrefsStore
import dev.streamdl.app.platform.fileAddress
import dev.streamdl.app.platform.isDownloadedFile
import dev.streamdl.app.player.LiveKeeper
import dev.streamdl.app.player.OpenedStream
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerIntents
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.player.ProgressReports
import dev.streamdl.app.player.buildPlayer
import dev.streamdl.app.player.endTolerance
import dev.streamdl.app.player.failedAtTheEnd
import dev.streamdl.app.player.lookInside
import dev.streamdl.app.player.sanitizeHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plays sound (radio, music, podcasts) while the app shows something else or nothing: a media
 * session with the system's own notification, lock screen controls and headset buttons, in the
 * foreground while it plays. The video player is another one ([dev.streamdl.app.player.PlayerActivity]).
 *
 * It is started by [Listen], for what the user has just chosen, and never by anybody else: it
 * is not exported and takes no media buttons after its end.
 */
@OptIn(UnstableApi::class)
class ListenService : MediaSessionService() {
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var sound: Sound? = null
    private var over = false

    override fun onCreate() {
        super.onCreate()
        Listen.service = this
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setChannelId(CHANNEL_ID).build())
        // The connection is back: a stream that broke off need not wait for its next try.
        lifecycleScope.launch { Connectivity.observe(this@ListenService).collect { online -> if (online) sound?.keeper?.onOnline() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_PLAY) takePending()
        // Nothing to play: started by something that is out of date (Media3 starts its service itself, too).
        if (sound == null) end()
        // Killed by the system it stays away: sound that starts by itself is no help.
        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    internal fun takePending() {
        if (over) return
        val request = Listen.take() ?: return
        sound?.release()
        val next = Sound(request).also { sound = it }
        val session = session
        if (session != null) {
            session.player = next.forSession
            session.setMediaButtonPreferences(BUTTONS)
        } else {
            val open = Listen.openIntent(this)?.let { PendingIntent.getActivity(this, OPEN_REQUEST, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
            val made = MediaSession.Builder(this, next.forSession)
                .setId(SESSION_ID)
                .setCallback(callback)
                .setBitmapLoader(LogoLoader { sound?.logo })
                .setMediaButtonPreferences(BUTTONS)
                .apply { open?.let(::setSessionActivity) }
                .build()
            this.session = made
            addSession(made)
        }
        next.open()
    }

    internal fun pause() {
        sound?.player?.pause()
    }

    internal fun resume() {
        sound?.player?.play()
    }

    internal fun seekTo(positionMs: Long) {
        sound?.seekTo(positionMs)
    }

    internal fun setSpeed(speed: Float) {
        sound?.player?.setPlaybackSpeed(speed)
    }

    /** Nothing plays, loads or shows after this. */
    internal fun end() {
        if (over) return
        over = true
        if (Listen.service === this) Listen.service = null
        free()
        pauseAllPlayersAndStopSelf()
    }

    private fun free() {
        sound?.release()
        sound = null
        session?.let { session ->
            if (isSessionAdded(session)) removeSession(session)
            session.release()
        }
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        over = true
        free()
        super.onDestroy()
        Listen.onServiceGone(this)
    }

    private val callback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            // The system and this app's own notification.
            if (controller.isTrusted) result.setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(STOP).build())
            return result.build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            // (Not in here: it ends the session that is asking.)
            if (customCommand.customAction == STOP.customAction) main.post { Listen.stop() }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** One thing that is listened to, with its own player. */
    private inner class Sound(private val request: PlayRequest) : Player.Listener, LiveKeeper.Owner {
        private val file = isDownloadedFile(request.url)
        private val address: Uri = if (file) fileAddress(request.url) else Uri.parse(request.url)
        private val headers = if (file) emptyList() else sanitizeHeaders(request.headers)
        private val stream = if (file) null else OpenedStream(address, request.stream?.sizeBytes)
        private val jobs = ArrayList<Job>()
        private var song: Song? = null
        private var started = false
        private var ended = false
        private var gone = false
        private var looks = 0
        private var resumedAtMs = 0L

        // (No subtitles.)
        val player = PlayerPrefs(SharedPrefsStore(this@ListenService, "player")).decodeSound.let { decode ->
            buildPlayer(this@ListenService, headers, "", mutableSetOf(), emptySet(), stream, backBufferMs = 0, radio = true, decodesSound = { decode })
        }
        val keeper = LiveKeeper(player, request.kind, LIVE_RETRY_MS, this)
        val forSession = ForSession()
        val logo = squareLogo(this@ListenService, lifecycleScope, request.poster)

        /** Awake between two tries of a stream that broke off: nothing plays then, and the player lets the device sleep. */
        private val awake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StreamDL:listening")?.apply { setReferenceCounted(false) }

        init {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            player.setWakeMode(if (file) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            // A picture is not decoded for nobody.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            player.addListener(keeper)
            player.addListener(this)
        }

        fun open() {
            player.playWhenReady = true
            jobs += lifecycleScope.launch {
                resumedAtMs = runCatching {
                    withContext(Dispatchers.IO) { CoreProvider.get().resumePosition(request.metaId, request.videoId) }
                }.getOrDefault(0L).coerceAtLeast(0)
                val item = MediaItem.Builder().setUri(address).setMediaMetadata(names()).build()
                if (resumedAtMs > 0) player.setMediaItem(item, resumedAtMs) else player.setMediaItem(item)
                player.prepare()
            }
            jobs += lifecycleScope.launch {
                var seconds = 0
                while (isActive) {
                    delay(1_000)
                    if (!player.isPlaying || keeper.live) continue
                    show()
                    if (++seconds % 10 == 0) report(PlaybackEvent.PROGRESS)
                }
            }
        }

        fun seekTo(positionMs: Long) {
            player.seekTo(positionMs)
            show()
        }

        fun release() {
            if (gone) return
            report(PlaybackEvent.STOPPED)
            gone = true
            jobs.forEach { it.cancel() }
            keeper.release()
            player.removeListener(this)
            player.release()
            awake?.takeIf { it.isHeld }?.release()
        }

        // -- what it shows

        /** For the notification, the lock screen and a headset's display. No address of its picture: other apps can read this. */
        private fun names(): MediaMetadata {
            val song = song
            val name = request.subtitle ?: request.title
            return MediaMetadata.Builder()
                .setTitle(song?.title ?: name)
                .setArtist(if (song != null) listOfNotNull(song.artist, request.title).joinToString(" · ") else request.title.takeIf { it != name })
                .setMediaType(if (keeper.live) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        }

        private fun rename() {
            val item = player.currentMediaItem ?: return
            val names = names()
            if (item.mediaMetadata != names) player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(names).build())
        }

        private fun show() {
            if (gone) return
            val live = keeper.live
            Listen.show {
                it.copy(
                    playing = player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                    loading = player.playbackState != Player.STATE_READY,
                    reconnecting = keeper.reconnecting,
                    live = live,
                    song = song,
                    positionMs = if (live) 0 else player.currentPosition.coerceAtLeast(0),
                    durationMs = if (live) 0 else player.duration.takeIf { d -> d != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
                    speed = player.playbackParameters.speed,
                )
            }
        }

        override fun onMetadata(metadata: Metadata) {
            var found = song
            var title: String? = null
            var artist: String? = null
            for (i in 0 until metadata.length()) {
                val entry = metadata.get(i)
                if (entry is IcyInfo) entry.title?.let { found = songOf(it, request.title) }
                // The same in the tags of a live playlist. (A file's own tags say what the app knows already.)
                if (entry is TextInformationFrame && keeper.live) when (entry.id) {
                    "TIT2" -> title = entry.values.firstOrNull()
                    "TPE1" -> artist = entry.values.firstOrNull()
                }
            }
            title?.let { found = songOf(if (artist.isNullOrBlank()) it else "$artist - $it", request.title) }
            if (found == song) return
            song = found
            rename()
            show()
        }

        // -- how it goes

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) onReady()
            if (playbackState == Player.STATE_ENDED && !keeper.onEnded()) finished()
            show()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (started && !playWhenReady) report(PlaybackEvent.PAUSED)
            show()
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = show()

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = show()

        private fun onReady() {
            val durationMs = player.duration
            if (resumedAtMs > 0 && durationMs != C.TIME_UNSET && durationMs > 0) {
                // Another, shorter file than last time: from the beginning.
                if (resumedAtMs >= durationMs - endTolerance(durationMs)) player.seekTo(0)
                resumedAtMs = 0
            }
            if (started) return
            started = true
            val picture = player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
            LiveTitles.shared.saw(request.metaId, live = keeper.live, sound = !picture)
            val activity = AppStartup.resumedActivity
            if (picture && activity != null) {
                Log.i(TAG, "listening: it has a picture, over to the video player")
                main.post {
                    Listen.stop()
                    PlayerIntents.start(activity, request)
                }
                return
            }
            report(PlaybackEvent.STARTED)
            val stream = request.stream ?: return
            if (keeper.live) return
            AppStartup.appScope.launch(Dispatchers.IO) {
                try {
                    CoreProvider.get().rememberStream(stream)
                } catch (t: Throwable) {
                    Log.w(TAG, "listening: the stream was not remembered (${t.javaClass.simpleName})")
                }
            }
        }

        /** It was played to its end. */
        private fun finished() {
            report(PlaybackEvent.ENDED)
            ended = true
            main.post { if (!gone) Listen.stop() }
        }

        override fun onPlayerError(error: PlaybackException) {
            // The code's name only: the exception's own text can hold the link.
            Log.w(TAG, "listening: playback failed (${error.errorCodeName}, started=$started)")
            if (keeper.onError(error) || lookIn(error)) return
            if (started && failedAtTheEnd(player.currentPosition, player.duration)) finished() else fail(errorText(error.errorCode))
        }

        /** A list with the station's address (.pls, .m3u) in the place of the sound: opened in its place. */
        private fun lookIn(error: PlaybackException): Boolean {
            if (error.errorCode != PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || started || stream == null || looks >= MAX_LOOKS) return false
            looks++
            val uri = player.currentMediaItem?.localConfiguration?.uri ?: return false
            jobs += lifecycleScope.launch {
                val found = lookInside(uri, headers, stream, radio = true)
                if (gone) return@launch
                if (found == null) {
                    fail(errorText(error.errorCode))
                    return@launch
                }
                player.setMediaItem(MediaItem.Builder().setUri(found.uri).setMimeType(found.mimeType).setMediaMetadata(names()).build())
                player.prepare()
            }
            return true
        }

        private fun errorText(code: Int): String = when {
            !file && !Connectivity.isOnline(this@ListenService) -> "You are offline."
            started -> "The server no longer answers."
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                "The player cannot read this stream."
            else -> "The server of this stream did not answer."
        }

        // (Later: the player is still in the middle of telling its listeners.)
        private fun fail(text: String) {
            main.post { if (!gone) Listen.fail(text) }
        }

        // -- live

        override fun onLive(signs: LiveSigns) {
            if (resumedAtMs > 0) player.seekToDefaultPosition()
            resumedAtMs = 0
            session?.setMediaButtonPreferences(LIVE_BUTTONS)
            rename()
            show()
        }

        override fun onLiveChanged() {
            if (keeper.reconnecting) awake?.acquire(LIVE_RETRY_MS + 60_000) else awake?.takeIf { it.isHeld }?.release()
            forSession.refresh()
            show()
        }

        override fun onLiveLost(over: Boolean) = fail(if (over) "This broadcast is over." else errorText(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))

        /** Where it is, as in the video player: for "Continue watching" and the next time. Nothing of the kind for what is live. */
        private fun report(event: PlaybackEvent) {
            if (gone || !started || ended || keeper.live) return
            val durationMs = player.duration
            if (durationMs == C.TIME_UNSET || durationMs <= 0) return
            ProgressReports.send(
                applicationContext,
                ProgressReport(
                    kind = request.kind, metaId = request.metaId, videoId = request.videoId, name = request.title, poster = request.poster,
                    season = request.season, episode = request.episode,
                    positionMs = if (event == PlaybackEvent.ENDED) durationMs else player.currentPosition.coerceIn(0, durationMs),
                    durationMs = durationMs, event = event,
                ),
            )
        }

        /**
         * The player as the session shows it. A stream that broke off and is opened anew "loads":
         * the player itself has nothing open between two tries, and the notification, and with it
         * the right to run in the background, would go.
         */
        inner class ForSession : ForwardingSimpleBasePlayer(player) {
            fun refresh() = invalidateState()

            override fun getState(): State {
                val state = super.getState()
                if (!keeper.reconnecting || state.timeline.isEmpty) return state
                return state.buildUpon().setPlaybackState(Player.STATE_BUFFERING).setPlayerError(null).build()
            }

            override fun handleStop(): ListenableFuture<*> {
                main.post { Listen.stop() }
                return Futures.immediateVoidFuture()
            }
        }
    }

    internal companion object {
        /** Started by [Listen], with something to play. */
        const val ACTION_PLAY = "dev.streamdl.app.PLAY_SOUND"

        private const val OPEN_REQUEST = 10
        private const val TAG = "StreamDL"
        private const val CHANNEL_ID = "listening"
        private const val SESSION_ID = "listening"
        private const val MAX_LOOKS = 2

        /** Nobody looks at it: longer than for a video. */
        private const val LIVE_RETRY_MS = 180_000L

        private val STOP = SessionCommand("dev.streamdl.app.STOP_LISTENING", Bundle.EMPTY)

        /** Next to play and pause. */
        private val BUTTONS = listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10).setDisplayName("Back 10 seconds").setPlayerCommand(Player.COMMAND_SEEK_BACK).setSlots(CommandButton.SLOT_BACK).build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10).setDisplayName("Forward 10 seconds").setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setSlots(CommandButton.SLOT_FORWARD).build(),
            CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName("Stop").setSessionCommand(STOP).setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW).build(),
        )

        /** Without the 10 s: they do nothing in a live stream, and the system's media controls show them all the same. */
        private val LIVE_BUTTONS = BUTTONS.takeLast(1)
    }
}
