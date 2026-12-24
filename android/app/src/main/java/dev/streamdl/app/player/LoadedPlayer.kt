package dev.streamdl.app.player

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.streamdl.app.bridge.TorrentStatus

/**
 * The player as its controls see it while a torrent plays: the light part of the seek bar is what
 * is on the device, not only what the player holds in memory.
 */
@OptIn(UnstableApi::class)
internal class LoadedPlayer(player: Player, private val status: () -> TorrentStatus?) : ForwardingPlayer(player) {
    private var part: LoadedPart? = null // of the video that is open

    init {
        // (Before the controls get this player: they draw the bar at the jump, after this.)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (part == null && playbackState != Player.STATE_IDLE) part = LoadedPart(player.currentPosition)
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) part?.jumped(newPosition.positionMs, status())
            }
        })
    }

    override fun getBufferedPosition(): Long = loaded(super.getBufferedPosition(), duration)
    override fun getContentBufferedPosition(): Long = loaded(super.getContentBufferedPosition(), contentDuration)

    private fun loaded(bufferedMs: Long, durationMs: Long) =
        part?.until(bufferedMs, durationMs, status()) ?: loadedUntil(bufferedMs, durationMs, status())
}
