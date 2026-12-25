package dev.streamdl.app.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.streamdl.app.live.LiveSigns
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.Reconnects
import dev.streamdl.app.live.isLive
import dev.streamdl.app.live.isStaleAfterPause
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LogoTile
import dev.streamdl.app.ui.common.windowDp
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyIsLiveStream
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIApplication

internal const val LIVE_LOST = "The live stream broke off."

/**
 * What is live in the iOS player, and sound without a picture. VLC does not say either: a
 * stream that has played for a few seconds and still has no length has none (the rules are the
 * shared ones, live/LiveRules.kt). A film is never touched by any of this. Main thread only.
 */
internal class IosLive {
    var live by mutableStateOf(false)
        private set

    /** There is nothing to see: it goes on when the screen is locked or the app is left. */
    var sound by mutableStateOf(false)
        private set
    var reconnecting by mutableStateOf(false)
        private set

    /** [live] and [sound] are known. */
    var decided = false
        private set

    private var ticks = 0
    private val reconnects = Reconnects(giveUpMs = 90_000L)
    private var openAt: Long? = null
    private var openedAt: Long? = null
    private var pausedAt: Long? = null

    /** It ended while it was paused: VLC stops what it cannot pause. */
    private var lost = false

    /** Every tick while it plays. */
    fun playing(request: PlayRequest, durationMs: Long, hasPicture: () -> Boolean) {
        val now = monotonicMillis()
        openedAt = null
        reconnecting = false
        reconnects.playing(now)
        reconnects.settle(now)
        if (decided || ++ticks < DECIDE_TICKS) return
        decided = true
        sound = !hasPicture()
        live = durationMs <= 0 && isLive(request.kind, LiveSigns(endless = true, audioOnly = sound))
        LiveTitles.shared.saw(request.metaId, live = live, sound = sound)
        // Nobody has to look at it.
        if (sound) UIApplication.sharedApplication.idleTimerDisabled = false
    }

    /** VLC says "ended" or "error". False: it was tried for long enough. */
    fun brokeOff(): Boolean {
        val now = monotonicMillis()
        if (pausedAt != null) {
            // Nobody waits for it.
            lost = true
            openAt = null
            reconnecting = false
            return true
        }
        // Still said of the connection before: VLC keeps it until the new one is there.
        openedAt?.let { if (now - it < OLD_STATE_MS) return true }
        if (openAt != null) return true
        openedAt = null
        val wait = reconnects.next(now) ?: return false.also { reconnecting = false }
        reconnecting = true
        openAt = now + wait
        return true
    }

    /** Every tick: whether it is time to open the stream anew. */
    fun opensNow(): Boolean {
        val now = monotonicMillis()
        if (now < (openAt ?: return false)) return false
        openAt = null
        openedAt = now
        return true
    }

    fun paused() {
        pausedAt = monotonicMillis()
    }

    /** Played again after a while: what is in memory is over by now, so it is opened anew. */
    fun resumesAnew(): Boolean {
        val since = pausedAt ?: return false
        pausedAt = null
        if (!live || !(lost || isStaleAfterPause(playlist = false, pausedMs = monotonicMillis() - since))) return false
        lost = false
        reconnecting = true
        openAt = monotonicMillis()
        return true
    }

    /** "Try again". */
    fun reset() {
        reconnects.reset()
        reconnecting = false
        openAt = null
        openedAt = null
        pausedAt = null
        lost = false
    }

    private companion object {
        /** 5 s of the 4 a second: VLC finds the tracks and the length one after the other. */
        const val DECIDE_TICKS = 20
        const val OLD_STATE_MS = 5_000L
    }
}

/** The lock screen and the headset for sound that goes on there: its name, play and pause. */
internal class IosNowPlaying(private val request: PlayRequest, private val live: Boolean, private val onPlay: () -> Unit, private val onPause: () -> Unit) {
    private val center = MPRemoteCommandCenter.sharedCommandCenter()
    private val targets = ArrayList<Pair<MPRemoteCommand, Any>>()

    init {
        listen(center.playCommand, onPlay)
        listen(center.pauseCommand, onPause)
        show(playing = true)
    }

    private fun listen(command: MPRemoteCommand, action: () -> Unit) {
        val target = command.addTargetWithHandler { _ ->
            action()
            MPRemoteCommandHandlerStatusSuccess
        }
        targets += command to target
    }

    fun show(playing: Boolean) {
        val info = HashMap<Any?, Any>()
        info[MPMediaItemPropertyTitle] = request.subtitle ?: request.title
        if (request.subtitle != null) info[MPMediaItemPropertyArtist] = request.title
        info[MPNowPlayingInfoPropertyIsLiveStream] = live
        info[MPNowPlayingInfoPropertyPlaybackRate] = if (playing) 1.0 else 0.0
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
    }

    fun close() {
        targets.forEach { (command, target) -> command.removeTarget(target) }
        targets.clear()
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
    }
}

/** Under the spinner and the buttons in the middle. (Those stay: Back is the only way out here.) */
@Composable
internal fun BoxScope.ReconnectingText() =
    Text("Reconnecting", Modifier.align(BiasAlignment(0f, 0.35f)), color = Color.White, style = MaterialTheme.typography.bodyMedium)

/** The logo of what has no picture, above the buttons in the middle. */
@Composable
internal fun BoxScope.SoundLogo(request: PlayRequest) {
    val size = if (windowDp().height < 480) 88.dp else 180.dp
    Artwork(
        request.poster, request.title, Modifier.align(BiasAlignment(0f, -0.6f)).size(size).clip(MaterialTheme.shapes.medium),
        contentScale = ContentScale.Fit, tile = LogoTile,
    )
}
