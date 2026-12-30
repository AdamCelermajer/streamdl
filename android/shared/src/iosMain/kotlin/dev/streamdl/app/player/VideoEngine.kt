package dev.streamdl.app.player

import platform.Foundation.NSURL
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

/** [VideoEngine] for a [PlaybackSession]: what VLC needs to be told, and what it cannot do. */
internal class VlcPlayback(private val vlc: VideoEngine) : PlaybackEngine {
    val view: UIView get() = vlc.view
    private val place = SoughtPlace()

    /**
     * VLC sends only a User-Agent and a Referer: a stream that needs more (a cookie, a token
     * header) would fail, or worse, play something else. Said plainly instead.
     */
    override fun refuses(headers: List<Pair<String, String>>): String? =
        "The iPhone player cannot open this stream.".takeIf { headers.any { (k, _) -> !k.equals("user-agent", true) && !k.equals("referer", true) } }

    override fun open(video: EngineVideo) {
        place.forget()
        vlc.open(
            if (video.local) fileLink(video.url) ?: video.url else video.url,
            video.headers.firstOrNull { it.first.equals("user-agent", true) }?.second,
            video.headers.firstOrNull { it.first.equals("referer", true) }?.second,
            video.startMs,
            (video.style.size.scale * 100).toInt(),
        )
    }

    override fun addSubtitle(file: SubtitleFile, select: Boolean) {
        (if (file.local) fileLink(file.url) else file.url)?.let { vlc.addSubtitle(it, select) }
    }

    private fun fileLink(path: String): String? = NSURL.fileURLWithPath(path).absoluteString

    override fun play() = vlc.play()
    override fun pause() = vlc.pause()
    override fun stop() {
        place.forget()
        vlc.stop()
    }
    override fun dispose() = vlc.dispose()
    override fun seekTo(ms: Long) {
        place.sent(ms, vlc.positionMs())
        vlc.seekTo(ms)
    }
    override fun positionMs() = place.at(vlc.positionMs())
    override fun durationMs() = vlc.durationMs()

    /** VLCMediaPlayerState values. */
    override fun state(): EngineState = when (vlc.state()) {
        0 -> EngineState.STOPPED
        1 -> EngineState.OPENING
        2 -> EngineState.BUFFERING
        3 -> EngineState.ENDED
        4 -> EngineState.ERROR
        5 -> EngineState.PLAYING
        6 -> EngineState.PAUSED
        else -> EngineState.OTHER
    }

    override fun isPlaying() = vlc.isPlaying()
    override fun hasPicture() = vlc.hasPicture()
    override fun setRate(rate: Float) = vlc.setRate(rate)
    override fun audioTracks() = vlc.audioTracks().map { PlayerTrack(it.id, it.name) }
    override fun currentAudio() = vlc.currentAudio()
    override fun selectAudio(id: Int) = vlc.selectAudio(id)
    override fun subtitleTracks() = vlc.subtitleTracks().map { PlayerTrack(it.id, it.name) }
    override fun currentSubtitle() = vlc.currentSubtitle()
    override fun selectSubtitle(id: Int) = vlc.selectSubtitle(id)

    /** VLC takes the size when the video is opened, and draws no box behind the text. */
    override fun setSubtitleStyle(style: SubtitleStyle) = false
    override fun chapters() = vlc.chapters().map { Chapter(it.startMs, it.name) }
    override val saysOldState: Boolean get() = true
}
