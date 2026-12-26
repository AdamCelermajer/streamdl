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
import dev.streamdl.app.live.Reconnects
import dev.streamdl.app.live.STALLED_MS
import dev.streamdl.app.live.isLive
import dev.streamdl.app.live.isStaleAfterPause
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.common.Artwork
import dev.streamdl.app.ui.common.LogoTile
import dev.streamdl.app.ui.common.windowDp

internal const val LIVE_LOST = "The live stream broke off."

/**
 * What is live in a [PlaybackSession], and sound without a picture. The engine does not say
 * either: a stream that has played for a few seconds and still has no length has none (the rules
 * are the shared ones, live/LiveRules.kt). A film is never touched by any of this. Main thread only.
 */
internal class LivePlayback(
    /** [PlaybackEngine.saysOldState] */
    private val saysOldState: Boolean,
    private val clock: () -> Long = ::monotonicMillis,
    /** [live] and [sound] are known now. */
    private val onDecided: (live: Boolean, sound: Boolean) -> Unit,
) {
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
    fun playing(kind: String, durationMs: Long, hasPicture: () -> Boolean) {
        val now = clock()
        openedAt = null
        reconnecting = false
        reconnects.playing(now)
        reconnects.settle(now)
        if (decided || ++ticks < DECIDE_TICKS) return
        decided = true
        sound = !hasPicture()
        live = durationMs <= 0 && isLive(kind, LiveSigns(endless = true, audioOnly = sound))
        onDecided(live, sound)
    }

    /** The engine says "ended" or "error". False: it was tried for long enough. */
    fun brokeOff(): Boolean {
        val now = clock()
        if (pausedAt != null) {
            // Nobody waits for it.
            lost = true
            openAt = null
            reconnecting = false
            return true
        }
        // Still said of the connection before: VLC keeps it until the new one is there.
        openedAt?.let { if (saysOldState && now - it < OLD_STATE_MS) return true }
        if (openAt != null) return true
        openedAt = null
        val wait = reconnects.next(now) ?: return false.also { reconnecting = false }
        reconnecting = true
        openAt = now + wait
        return true
    }

    private var stuckSince: Long? = null

    /** Every tick, [waits]: [PlaybackEngine.waitsForMore]. True: for so long that it has to be opened anew. */
    fun isStuck(waits: Boolean): Boolean {
        val now = clock()
        val since = stuckSince.takeIf { waits && live && pausedAt == null }
        stuckSince = if (waits) since ?: now else null
        if (since == null || now - since < STALLED_MS) return false
        stuckSince = null
        return true
    }

    /** Every tick: whether it is time to open the stream anew. */
    fun opensNow(): Boolean {
        val now = clock()
        if (now < (openAt ?: return false)) return false
        openAt = null
        openedAt = now
        return true
    }

    fun paused() {
        pausedAt = clock()
    }

    /** Played again after a while: what is in memory is over by now, so it is opened anew. */
    fun resumesAnew(): Boolean {
        val since = pausedAt ?: return false
        pausedAt = null
        if (!live || !(lost || isStaleAfterPause(playlist = false, pausedMs = clock() - since))) return false
        lost = false
        reconnecting = true
        openAt = clock()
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
        /** 5 s of the 4 a second: the engine finds the tracks and the length one after the other. */
        const val DECIDE_TICKS = 20
        const val OLD_STATE_MS = 5_000L
    }
}

/** Under the spinner and the buttons in the middle. (Those stay: Back is the only way out on an iPhone.) */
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
