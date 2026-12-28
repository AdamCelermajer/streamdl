package dev.streamdl.app.player

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.streamdl.app.platform.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Looks at a player once a second for [FilmFirst]. A TV has enough to do with the film alone. Main thread only. */
@OptIn(UnstableApi::class)
internal class FilmWatch(private val scope: CoroutineScope) {
    private val film = FilmFirst(always = Platform.current.isTv)
    private var looking: Job? = null

    /** [player] is the one now. [localFile]: it reads little ahead, and needs no line. */
    fun start(player: ExoPlayer, localFile: Boolean) {
        looking?.cancel()
        film.begin()
        looking = scope.launch {
            while (isActive) {
                look(player, localFile)
                delay(1_000)
            }
        }
    }

    fun stop() {
        looking?.cancel()
        film.end()
    }

    private fun look(player: ExoPlayer, localFile: Boolean) {
        val waits = player.playbackState == Player.STATE_BUFFERING
        // (Sound without a picture is no film.)
        val plays = player.playWhenReady && (waits || player.playbackState == Player.STATE_READY && player.videoFormat != null)
        when {
            player.playbackState == Player.STATE_ENDED -> film.end()
            // (Of what is live there is never much ahead.)
            localFile || player.isCurrentMediaItemLive -> film.look(plays, waits)
            else -> film.look(plays, waits, player.totalBufferedDuration, player.isLoading)
        }
    }
}
