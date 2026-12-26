package dev.streamdl.app.player

import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyIsLiveStream
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess

/** The lock screen and the headset for sound that goes on there: its name, play and pause. */
internal class IosNowPlaying(private val request: PlayRequest, private val live: Boolean, private val onPlay: () -> Unit, private val onPause: () -> Unit) : NowPlaying {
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

    override fun show(playing: Boolean) {
        val info = HashMap<Any?, Any>()
        info[MPMediaItemPropertyTitle] = request.subtitle ?: request.title
        if (request.subtitle != null) info[MPMediaItemPropertyArtist] = request.title
        info[MPNowPlayingInfoPropertyIsLiveStream] = live
        info[MPNowPlayingInfoPropertyPlaybackRate] = if (playing) 1.0 else 0.0
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
    }

    override fun close() {
        targets.forEach { (command, target) -> command.removeTarget(target) }
        targets.clear()
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
    }
}
