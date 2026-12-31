package dev.streamdl.app.player

import dev.streamdl.app.platform.toNSData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.writeToFile
import platform.UIKit.UIView

/**
 * The video player under the iOS player screen: VLCKit (MobileVLCKit 3), implemented in Swift
 * (`ios/StreamDL/VlcEngine.swift`), because VLCKit is an Objective-C framework that only the app
 * links. The controls around it are Compose ([IosPlayerScreen]). Main thread only.
 *
 * Kept small and plain for Swift: Strings, numbers, no suspend functions, no default arguments.
 */
interface VideoEngine {
    /**
     * Opens [url] (http(s) or file) and starts playing at [startMs]. [userAgent] and [referrer]
     * are the only request headers VLC can send. [subtitleScale]: subtitle text size in percent
     * (100 = VLC's default).
     */
    fun open(url: String, userAgent: String?, referrer: String?, startMs: Long, subtitleScale: Int)

    /** Adds a subtitle file (an addon's, http(s), or a saved one) to the open video; [select] shows it at once. */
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

    /** False: the picture is not decoded and drawn (an app may not draw while it is not on the screen), the sound goes on. */
    fun showPicture(on: Boolean)

    fun setRate(rate: Float)

    fun audioTracks(): List<EngineTrack>
    fun currentAudio(): Int
    fun selectAudio(id: Int)

    /** Subtitle tracks of the video and the added files; not "Disable" (id -1). */
    fun subtitleTracks(): List<EngineTrack>

    /** The shown subtitle track; -1: none. */
    fun currentSubtitle(): Int
    fun selectSubtitle(id: Int)

    /** Subtitles are shown so much later than their file says; below 0: earlier. Of the open video only. */
    fun delaySubtitles(ms: Int)

    /** The sound comes so much later than its picture; below 0: earlier. Of the open video only. */
    fun delaySound(ms: Int)

    /** The chapters of the file; empty while they are not known, or when it has none. */
    fun chapters(): List<EngineChapter>
}

/** A chapter as VLC lists it. */
class EngineChapter(val startMs: Long, val name: String?)

/** A track as VLC lists it. Of a sound track also its codec, as VLC's four letters in a number, and its channels; 0: not said. */
class EngineTrack(val id: Int, val name: String, val codec: Int, val channels: Int)

/** Makes a [VideoScreen] for each player (Swift: `VlcEngineFactory`). */
interface VideoEngineFactory {
    /** [small]: the videos can be shown in the small window. They are drawn in another way then. */
    fun screen(small: Boolean): VideoScreen
}

/**
 * Where one player shows its videos, one after the other: in its own screen, or in the system's small window over
 * other apps (Swift: `VlcScreen`). Main thread only.
 */
interface VideoScreen {
    val view: UIView

    /** For the next video; the one before is not shown any more. */
    fun engine(): VideoEngine
    fun listen(events: SmallWindowEvents)

    /** The device has a small window, and the video of now can be shown there. */
    fun canBeSmall(): Boolean

    /** The small window is there, or on its way. */
    fun isSmall(): Boolean

    /** It is there, but nobody can see it: the phone is locked. */
    fun isHidden(): Boolean
    fun makeSmall()
    fun makeFull()

    /** What plays, for the small window's own bar and button. It counts on from [positionMs] by itself. */
    fun show(playing: Boolean, positionMs: Long, durationMs: Long, speed: Float, live: Boolean, sound: Boolean)

    /** For good: the small window goes, too. */
    fun dispose()
}

/** What happens in the small window. */
interface SmallWindowEvents {
    /** [asked]: by its button, not because the app was being left. */
    fun opened(asked: Boolean)

    /** It wants to go back into the player's screen, which has to be there when [done] is called. */
    fun back(done: () -> Unit)

    /** It is gone: [back] into the player's screen, or closed. */
    fun closed(back: Boolean)

    /** The phone was locked, or unlocked. */
    fun hidden(on: Boolean)
    fun play()
    fun pause()
    fun seekBy(ms: Long)
}

/** [VideoEngine] for a [PlaybackSession]: what VLC needs to be told, and what it cannot do. */
internal class VlcPlayback(private val vlc: VideoEngine) : PlaybackEngine {
    private val place = SoughtPlace()
    private val files = OfferedSubtitles(object : OfferedSubtitles.Tracks {
        override fun ids() = vlc.subtitleTracks().map { it.id }
        override fun current() = vlc.currentSubtitle()
        override fun select(id: Int) {
            fetching?.cancel()
            vlc.selectSubtitle(id)
        }

        /** (VLC itself reads no packed file, and an old one with the wrong letters.) */
        override fun load(file: SubtitleFile) {
            fetching?.cancel()
            fetching = scope.launch {
                val text = withTimeoutOrNull(FETCH_MS) { subtitleText(file.url, file.lang) } ?: return@launch
                val ending = if (text.startsWith("WEBVTT")) "vtt" else if ("[Script Info]" in text.take(1000)) "ass" else "srt"
                val path = "${NSTemporaryDirectory()}subtitles${fetched.size}.$ending"
                if (!text.encodeToByteArray().toNSData().writeToFile(path, atomically = true)) return@launch
                fetched += path
                fileLink(path)?.let { vlc.addSubtitle(it, true) }
            }
        }
        override fun shownLanguage() = vlc.subtitleTracks().firstOrNull { it.id == vlc.currentSubtitle() }?.let { languageOfName(it.name) }
        override fun isOpen() = open
    })
    private val scope = MainScope()
    private var fetching: Job? = null
    private val fetched = ArrayList<String>()
    private var open = false
    private var delayMs = 0
    private var delayed = 0
    private var soundMs = 0
    private var soundDelayed = 0

    /**
     * VLC sends only a User-Agent and a Referer: a stream that needs more (a cookie, a token
     * header) would fail, or worse, play something else. Said plainly instead.
     */
    override fun refuses(headers: List<Pair<String, String>>): String? =
        "The iPhone player cannot open this stream.".takeIf { headers.any { (k, _) -> !k.equals("user-agent", true) && !k.equals("referer", true) } }

    override fun open(video: EngineVideo) {
        place.forget()
        forgetFiles()
        open = false
        delayMs = 0
        delayed = 0
        soundMs = 0
        soundDelayed = 0
        vlc.open(
            if (video.local) fileLink(video.url) ?: video.url else video.url,
            video.headers.firstOrNull { it.first.equals("user-agent", true) }?.second,
            video.headers.firstOrNull { it.first.equals("referer", true) }?.second,
            video.startMs,
            (video.style.size.scale * 100).toInt(),
        )
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun forgetFiles() {
        files.forget()
        fetching?.cancel()
        fetched.forEach { NSFileManager.defaultManager.removeItemAtPath(it, null) }
        fetched.clear()
    }

    override fun addSubtitle(file: SubtitleFile, select: Boolean) = files.add(file, select)
    override val takesAllSubtitles: Boolean get() = true

    private fun fileLink(path: String): String? = NSURL.fileURLWithPath(path).absoluteString

    override fun play() = vlc.play()
    override fun pause() = vlc.pause()
    override fun stop() {
        place.forget()
        vlc.stop()
    }
    override fun dispose() {
        vlc.dispose()
        forgetFiles()
        scope.cancel()
    }
    override fun seekTo(ms: Long) {
        place.sent(ms, vlc.positionMs())
        vlc.seekTo(ms)
    }
    override fun positionMs() = place.at(vlc.positionMs())
    override fun durationMs() = vlc.durationMs()

    /** VLCMediaPlayerState values. */
    override fun state(): EngineState {
        if (!open) open = vlc.isPlaying() && (vlc.audioTracks().isNotEmpty() || vlc.hasPicture())
        files.look()
        // (VLC keeps it with the video, and knows that only once it plays.)
        if (delayed != delayMs && vlc.isPlaying()) {
            delayed = delayMs
            vlc.delaySubtitles(delayMs)
        }
        if (soundDelayed != soundMs && vlc.isPlaying()) {
            soundDelayed = soundMs
            vlc.delaySound(soundMs)
        }
        return stateOf(vlc.state())
    }

    private fun stateOf(vlc: Int): EngineState = when (vlc) {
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
    override fun showPicture(on: Boolean) = vlc.showPicture(on)
    override fun setRate(rate: Float) = vlc.setRate(rate)
    override fun audioTracks() = vlc.audioTracks().map { PlayerTrack(it.id, it.name, info = infoOf(it.name), channels = it.channels, format = soundFormat(it.codec)) }
    override fun currentAudio() = vlc.currentAudio()
    override fun selectAudio(id: Int) = vlc.selectAudio(id)

    override fun subtitleTracks(): List<PlayerTrack> {
        val inside = files.inside()
        return vlc.subtitleTracks().filter { it.id in inside }.map { PlayerTrack(it.id, it.name, info = infoOf(it.name)) } + files.files.map { (id, file) ->
            val kind = subtitleKind(file.label) ?: subtitleKind(file.lang)
            PlayerTrack(id, file.lang, info = SubtitleTrackInfo(languageCode(file.lang), languageName(file.lang), file.label, file.addon.ifBlank { "Subtitle addon" }, kind))
        }
    }

    private fun infoOf(name: String): SubtitleTrackInfo {
        val (said, own) = trackOfName(name)
        val language = said ?: languageOfName(name)
        return SubtitleTrackInfo(language?.let(::languageCode), language?.let(::languageName), own, addon = null, subtitleKind(own))
    }

    override fun currentSubtitle() = files.current()
    override fun selectSubtitle(id: Int) = files.select(id)
    override fun delaySubtitles(ms: Int) {
        delayMs = ms
    }
    override fun delaySound(ms: Int) {
        soundMs = ms
    }

    /** VLC takes the size when the video is opened, and draws no box behind the text. */
    override fun setSubtitleStyle(style: SubtitleStyle) = false
    override fun chapters() = vlc.chapters().map { Chapter(it.startMs, it.name) }
    override val saysOldState: Boolean get() = true

    private companion object {
        /** A file that takes longer counts as one that is not to be had ([OfferedSubtitles]). */
        const val FETCH_MS = 13_000L
    }
}
