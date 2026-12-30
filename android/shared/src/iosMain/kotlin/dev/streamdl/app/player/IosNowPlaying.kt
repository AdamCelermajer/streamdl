@file:OptIn(ExperimentalForeignApi::class)

package dev.streamdl.app.player

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeAudio
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeVideo
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyIsLiveStream
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * What plays, for Control Center, the lock screen and the buttons of a headset. A headset that is taken
 * off and a call pause it. Main thread only.
 */
internal class IosNowPlaying(private val request: PlayRequest, private val keys: PlayerKeys) : NowPlaying {
    private val center = MPRemoteCommandCenter.sharedCommandCenter()
    private val targets = ArrayList<Pair<MPRemoteCommand, Any>>()
    private val observers = ArrayList<NSObjectProtocol>()
    private var artwork: MPMediaItemArtwork? = null
    private var shown: NowPlayingState? = null
    private var closed = false

    /** These need a length: a live stream has none. */
    private val places = listOf(center.skipBackwardCommand, center.skipForwardCommand, center.changePlaybackPositionCommand)

    init {
        listen(center.playCommand) { keys.play() }
        listen(center.pauseCommand) { keys.pause() }
        listen(center.togglePlayPauseCommand) { keys.toggle() }
        center.skipBackwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
        center.skipForwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
        listen(center.skipBackwardCommand) { keys.seekBy(-SKIP_SECONDS * 1000L) }
        listen(center.skipForwardCommand) { keys.seekBy(SKIP_SECONDS * 1000L) }
        listen(center.changePlaybackPositionCommand) { event ->
            (event as? MPChangePlaybackPositionCommandEvent)?.let { keys.seekTo((it.positionTime * 1000).toLong()) }
        }
        // iOS moves the sound to the speaker when the headset is gone.
        observe(AVAudioSessionRouteChangeNotification) { note ->
            if (note.number(AVAudioSessionRouteChangeReasonKey) == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) keys.pause()
        }
        observe(AVAudioSessionInterruptionNotification) { note ->
            if (note.number(AVAudioSessionInterruptionTypeKey) == AVAudioSessionInterruptionTypeBegan) {
                keys.interrupted()
            } else {
                val options = note.number(AVAudioSessionInterruptionOptionKey) ?: 0uL
                keys.interruptionOver(goOn = options and AVAudioSessionInterruptionOptionShouldResume != 0uL)
            }
        }
        loadPicture()
    }

    private fun listen(command: MPRemoteCommand, action: (MPRemoteCommandEvent?) -> Unit) {
        val target = command.addTargetWithHandler { event ->
            action(event)
            MPRemoteCommandHandlerStatusSuccess
        }
        targets += command to target
    }

    private fun observe(name: String?, action: (NSNotification) -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) { note -> note?.let(action) }
    }

    private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedLongValue

    private fun loadPicture() {
        val link = request.poster?.takeIf(::isWebLink)?.let { NSURL.URLWithString(it) } ?: return
        NSURLSession.sharedSession.dataTaskWithURL(link) { data, _, _ ->
            val picture = data?.let { UIImage.imageWithData(it) } ?: return@dataTaskWithURL
            dispatch_async(dispatch_get_main_queue()) {
                if (closed) return@dispatch_async
                artwork = MPMediaItemArtwork(boundsSize = picture.size) { _ -> picture }
                shown?.let(::show)
            }
        }.resume()
    }

    override fun show(now: NowPlayingState) {
        shown = now
        places.forEach { it.enabled = now.durationMs > 0 && !now.live }
        val info = HashMap<Any?, Any>()
        info[MPMediaItemPropertyTitle] = request.subtitle ?: request.title
        if (request.subtitle != null) info[MPMediaItemPropertyArtist] = request.title
        artwork?.let { info[MPMediaItemPropertyArtwork] = it }
        info[MPNowPlayingInfoPropertyMediaType] = if (now.sound) MPNowPlayingInfoMediaTypeAudio else MPNowPlayingInfoMediaTypeVideo
        info[MPNowPlayingInfoPropertyIsLiveStream] = now.live
        if (now.durationMs > 0 && !now.live) {
            info[MPMediaItemPropertyPlaybackDuration] = now.durationMs / 1000.0
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = now.positionMs / 1000.0
        }
        info[MPNowPlayingInfoPropertyPlaybackRate] = if (now.playing) now.speed.toDouble() else 0.0
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
    }

    override fun close() {
        if (closed) return
        closed = true
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        observers.clear()
        targets.forEach { (command, target) -> command.removeTarget(target) }
        targets.clear()
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
    }

    private companion object {
        const val SKIP_SECONDS = 10
    }
}
