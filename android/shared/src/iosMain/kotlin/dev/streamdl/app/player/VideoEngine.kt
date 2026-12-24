package dev.streamdl.app.player

import platform.UIKit.UIView

/**
 * The video player under the iOS player screen: VLCKit (MobileVLCKit 3), implemented in Swift
 * (`ios/StreamDL/VlcEngine.swift`), because VLCKit is an Objective-C framework that only the app
 * links. The controls around it are Compose ([IosPlayerScreen]). Main thread only.
 *
 * Kept small and plain for Swift: Strings, numbers, no suspend functions, no default arguments.
 */
interface VideoEngine {
    /** The view the video is drawn into. */
    val view: UIView

    /**
     * Opens [url] (http(s) or file) and starts playing at [startMs]. [userAgent] and [referrer]
     * are the only request headers VLC can send. [subtitleScale]: subtitle text size in percent
     * (100 = VLC's default).
     */
    fun open(url: String, userAgent: String?, referrer: String?, startMs: Long, subtitleScale: Int)

    /** Adds a subtitle file (an addon's, http(s)) to the open video; [select] shows it at once. */
    fun addSubtitle(url: String, select: Boolean)

    fun play()
    fun pause()

    /** Stops the video (before it is opened again). */
    fun stop()

    /**
     * Stops for good and lets go of the player, without holding up the main thread: stopping a
     * stalled network stream can take seconds. Later calls do nothing.
     */
    fun dispose()

    fun seekTo(ms: Long)

    /** Position in ms (0 before the start). */
    fun positionMs(): Long

    /** Length in ms; 0 or less while not known (a live stream). */
    fun durationMs(): Long

    /** VLCMediaPlayerState: 0 stopped, 1 opening, 2 buffering, 3 ended, 4 error, 5 playing, 6 paused, 7 a stream was added. */
    fun state(): Int

    fun isPlaying(): Boolean

    /** The stream has a picture, not only sound. */
    fun hasPicture(): Boolean

    fun setRate(rate: Float)

    fun audioTracks(): List<EngineTrack>
    fun currentAudio(): Int
    fun selectAudio(id: Int)

    /** Subtitle tracks of the video and the added files; not "Disable" (id -1). */
    fun subtitleTracks(): List<EngineTrack>

    /** The shown subtitle track; -1: none. */
    fun currentSubtitle(): Int
    fun selectSubtitle(id: Int)

    /** The chapters of the file; empty while they are not known, or when it has none. */
    fun chapters(): List<EngineChapter>
}

/** A chapter as VLC lists it. */
class EngineChapter(val startMs: Long, val name: String?)

/** A track as VLC lists it. */
class EngineTrack(val id: Int, val name: String)

/** Makes a fresh [VideoEngine] for each player screen (Swift: `VlcEngineFactory`). */
interface VideoEngineFactory {
    fun create(): VideoEngine
}

/** VLCMediaPlayerState values ([VideoEngine.state]). */
internal object EngineState {
    const val STOPPED = 0
    const val OPENING = 1
    const val BUFFERING = 2
    const val ENDED = 3
    const val ERROR = 4
    const val PLAYING = 5
    const val PAUSED = 6
}
