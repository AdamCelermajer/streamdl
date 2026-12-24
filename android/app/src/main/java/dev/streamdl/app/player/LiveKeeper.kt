package dev.streamdl.app.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.extractor.metadata.icy.IcyHeaders
import dev.streamdl.app.live.BEHIND_LIVE_MS
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveSigns
import dev.streamdl.app.live.Reconnects
import dev.streamdl.app.live.STALLED_MS
import dev.streamdl.app.live.hasLiveWindow
import dev.streamdl.app.live.isLive
import dev.streamdl.app.live.isStaleAfterPause
import kotlin.math.abs

/**
 * Finds out whether what a player plays is live, and keeps a live stream going: one that breaks
 * off or stalls is opened anew for a while, one that falls out of what its server still has goes
 * back to the broadcast. For the video player and for sound in the background; the rules are in
 * live/LiveRules.kt. One for each player. Main thread only.
 *
 * It is a listener of the player and must be added before the one that asks it.
 */
@OptIn(UnstableApi::class)
internal class LiveKeeper(
    private val player: ExoPlayer,
    /** The title's type: a hint, no more. */
    private val kind: String,
    /** How long a stream that broke off is tried again. */
    giveUpMs: Long,
    private val owner: Owner,
) : Player.Listener {
    interface Owner {
        /** The stream is live. Said once, before the player is ready. */
        fun onLive(signs: LiveSigns)

        /** [reconnecting], [behind] or [window] is another. */
        fun onLiveChanged()

        /** It broke off and stays away; [over]: its server says that the broadcast has ended. */
        fun onLiveLost(over: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    private val reconnects = Reconnects(giveUpMs)
    private val timelineWindow = Timeline.Window()

    var live = false
        private set

    /** It broke off and is opened anew. */
    var reconnecting = false
        private set

    /** The server keeps enough of the past for a seek bar. */
    var window = false
        private set

    /** What plays is that far from the broadcast that "Go live" makes sense. */
    var behind = false
        private set

    private var playlist = false

    /** Its list, or what else says how long it is, has been read. */
    private var opened = false
    private var pausedAt = 0L

    /** It broke off while it was paused: opened anew when it is to play again. */
    private var openToPlay = false

    /** It has been heard or seen at least once. */
    private var played = false
    private var jumpedAt = Long.MIN_VALUE / 2

    fun release() {
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
    }

    // -- what it is

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (!opened) startFilm(timeline)
        look()
    }

    override fun onTracksChanged(tracks: Tracks) = look()

    private fun look() {
        if (live) {
            follow()
            return
        }
        val timeline = player.currentTimeline
        val tracks = player.currentTracks
        if (timeline.isEmpty || tracks.isEmpty) return
        timeline.getWindow(player.currentMediaItemIndex, timelineWindow)
        if (timelineWindow.isPlaceholder) return
        val manifest = player.currentManifest
        val signs = LiveSigns(
            endless = timelineWindow.isLive,
            playlist = manifest != null,
            growing = isGrowing(),
            audioOnly = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.containsType(C.TRACK_TYPE_VIDEO),
            station = icyHeadersOf(tracks)?.let { it.metadataInterval > 0 } == true,
        )
        if (!isLive(kind, signs)) return
        live = true
        playlist = signs.playlist
        Log.i(TAG, "player: a live stream (playlist=${signs.playlist}, sound only=${signs.audioOnly})")
        follow()
        owner.onLive(signs)
        main.postDelayed(tick, TICK_MS)
        // It was not known to be live when it began to load.
        if (player.playbackState == Player.STATE_BUFFERING) watchStall()
    }

    /**
     * A film that its server still converts begins at its beginning. Left alone, the player starts at
     * what was converted last, as for a channel.
     */
    private fun startFilm(timeline: Timeline) {
        if (timeline.isEmpty) return
        timeline.getWindow(player.currentMediaItemIndex, timelineWindow)
        if (timelineWindow.isPlaceholder) return
        opened = true
        val atItsPlace = abs(player.currentPosition - timelineWindow.defaultPositionMs) > 1 // resumed
        if (Kinds.isFilm(kind) && timelineWindow.isLive && isGrowing() && !atItsPlace) player.seekTo(1) // (0 is "wherever you like" to it)
    }

    /** (Many servers that convert a film do not say EVENT, but nothing has left the list yet.) */
    private fun isGrowing(): Boolean {
        val media = (player.currentManifest as? HlsManifest)?.mediaPlaylist ?: return false
        return media.playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_EVENT || media.mediaSequence == 0L
    }

    /** Where the player is in what its server has. */
    private fun follow() {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        timeline.getWindow(player.currentMediaItemIndex, timelineWindow)
        // While it is opened anew the window is a stand-in: nothing is known then.
        if (timelineWindow.isPlaceholder) return
        val window = playlist && hasLiveWindow(timelineWindow.isSeekable, timelineWindow.durationMs)
        val behind = playlist && timelineWindow.defaultPositionMs != C.TIME_UNSET && !reconnecting &&
            timelineWindow.defaultPositionMs - player.currentPosition > BEHIND_LIVE_MS
        if (window == this.window && behind == this.behind) return
        this.window = window
        this.behind = behind
        owner.onLiveChanged()
    }

    private val tick = object : Runnable {
        override fun run() {
            follow()
            reconnects.settle(now())
            main.postDelayed(this, TICK_MS)
        }
    }

    // -- how it goes

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (!live) return
        main.removeCallbacks(stalled)
        when (playbackState) {
            Player.STATE_BUFFERING -> watchStall()
            Player.STATE_READY -> {
                played = true
                if (player.playWhenReady) reconnects.playing(now())
                setReconnecting(false)
            }
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!live) return
        if (!playWhenReady) {
            pausedAt = now()
            // Nobody waits for it: neither the next try nor the end of the tries.
            main.removeCallbacks(open)
            if (reconnecting) openToPlay = true
            setReconnecting(false)
            reconnects.reset()
            return
        }
        val stale = isStaleAfterPause(playlist, now() - pausedAt)
        // (Below 0: the server has dropped what was paused.)
        if (openToPlay || stale || (playlist && player.currentPosition < 0)) openAnew()
        else if (player.playbackState == Player.STATE_BUFFERING) watchStall()
    }

    /** A phone call: the player waits by itself, without being paused. */
    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (!live) return
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) pausedAt = now()
        else if (player.playWhenReady && isStaleAfterPause(playlist, now() - pausedAt)) openAnew()
    }

    /** The player gives up on a stream. True: it is dealt with here. */
    fun onError(error: PlaybackException): Boolean {
        if (!live) return false
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && now() - jumpedAt > STALLED_MS) {
            jumpedAt = now()
            openAnew()
            return true
        }
        // What cannot be decoded or shown here does not get better by asking again.
        return error.errorCode < PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && brokeOff()
    }

    /** The player has nothing more to play. True: it is dealt with here. */
    fun onEnded(): Boolean {
        if (!live) return false
        val manifest = player.currentManifest
        val over = (manifest as? HlsManifest)?.mediaPlaylist?.hasEndTag == true || (manifest as? DashManifest)?.dynamic == false
        // A station whose server closed the connection "ends" as well.
        if (over || !brokeOff()) owner.onLiveLost(over)
        return true
    }

    /** The connection is back: no need to wait for the next try. */
    fun onOnline() {
        if (!live || !reconnecting) return
        main.removeCallbacks(open)
        main.post(open)
    }

    private var restingSince: Long? = null
    private var keepsAll = false

    /** Nobody is there: the stream is no longer loaded, until [wake]. True: it is live, and rests. */
    fun rest(): Boolean {
        if (!live || player.playbackState == Player.STATE_IDLE) return false
        restingSince = now()
        keepsAll = isGrowing()
        player.stop()
        return true
    }

    /** Opened again at the same place, or at the broadcast when the server has dropped that. False: it did not rest. */
    fun wake(): Boolean {
        val since = restingSince ?: return false
        restingSince = null
        if (player.playbackState != Player.STATE_IDLE) return true // opened anew already
        // A place is counted from the oldest that the server has, and that has moved on.
        val place = player.currentPosition - if (keepsAll) 0 else now() - since
        if (playlist && place > 0) player.seekTo(place) else player.seekToDefaultPosition()
        player.prepare()
        return true
    }

    /** Back to the broadcast. */
    fun goLive() {
        if (!live) return
        if (playlist && player.playbackState != Player.STATE_IDLE) player.seekToDefaultPosition() else openAnew()
        player.play()
        follow()
    }

    private val stalled = Runnable {
        if (live && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING && !brokeOff()) owner.onLiveLost(over = false)
    }

    /** Some channels take their time to begin: the first start is waited for longer. */
    private fun watchStall() {
        main.removeCallbacks(stalled)
        main.postDelayed(stalled, if (played) STALLED_MS else FIRST_START_MS)
    }

    private val open = Runnable { openAnew() }

    /** False: it was tried for long enough. */
    private fun brokeOff(): Boolean {
        main.removeCallbacks(stalled)
        main.removeCallbacks(open)
        if (!player.playWhenReady) {
            openToPlay = true
            return true
        }
        val wait = reconnects.next(now()) ?: return false
        Log.i(TAG, "player: the live stream broke off, opening it again in $wait ms")
        setReconnecting(true)
        main.postDelayed(open, wait)
        return true
    }

    /** Opens the same stream again, at the broadcast. */
    private fun openAnew() {
        openToPlay = false
        // (Also one that is loading or has ended: the player opens only what it does not hold.)
        if (player.playbackState != Player.STATE_IDLE) player.stop()
        player.seekToDefaultPosition()
        player.prepare()
    }

    private fun setReconnecting(on: Boolean) {
        if (reconnecting == on) return
        reconnecting = on
        owner.onLiveChanged()
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val TAG = "StreamDL"
        const val TICK_MS = 1_000L
        const val FIRST_START_MS = 45_000L
    }
}

/** What a radio server says of itself (its name, whether it sends titles), kept with the sound's format. */
@OptIn(UnstableApi::class)
internal fun icyHeadersOf(tracks: Tracks): IcyHeaders? {
    for (group in tracks.groups) {
        for (i in 0 until group.length) {
            val metadata = group.getTrackFormat(i).metadata ?: continue
            for (k in 0 until metadata.length()) (metadata.get(k) as? IcyHeaders)?.let { return it }
        }
    }
    return null
}
