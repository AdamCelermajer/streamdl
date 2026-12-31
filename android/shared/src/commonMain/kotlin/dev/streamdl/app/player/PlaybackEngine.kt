package dev.streamdl.app.player

/**
 * What a [PlaybackSession] plays on: VLC on the iPhone, mpv on the desktop. It opens what it is
 * told and says how things are; what follows from that is the session's. Main thread only, and no
 * call waits for anything.
 */
internal interface PlaybackEngine {
    /** Why this engine cannot send [headers] with its requests, in words. Null: it can. */
    fun refuses(headers: List<Pair<String, String>>): String? = null

    /** Opens [video] and plays it. */
    fun open(video: EngineVideo)

    /** Adds a subtitle file to the open video; [select] shows it at once. */
    fun addSubtitle(file: SubtitleFile, select: Boolean)

    fun play()
    fun pause()

    /** Stops the video, before it is opened again. */
    fun stop()

    /** Stops for good. Later calls do nothing. */
    fun dispose()

    fun seekTo(ms: Long)

    /** 0 before the start. */
    fun positionMs(): Long

    /** 0 or less while it is not known, or for what has no end. */
    fun durationMs(): Long
    fun state(): EngineState
    fun isPlaying(): Boolean

    /** All of the video is here, up to its end. False where the engine does not say. */
    fun isLoaded(): Boolean = false

    /** It plays, but nothing comes before more has arrived. False where the engine does not say. */
    fun waitsForMore(): Boolean = false

    /** There is a picture, not only sound. */
    fun hasPicture(): Boolean

    /** False: only the sound goes on, until it is true again. Of the open video. */
    fun showPicture(on: Boolean) {}
    fun setRate(rate: Float)

    fun audioTracks(): List<PlayerTrack>
    fun currentAudio(): Int
    fun selectAudio(id: Int)

    fun subtitleTracks(): List<PlayerTrack>

    /** A subtitle file costs nothing before it is chosen: all there are can be offered. */
    val takesAllSubtitles: Boolean get() = false

    /** -1: none is shown. */
    fun currentSubtitle(): Int
    fun selectSubtitle(id: Int)

    /** Subtitles come so much later than their file says; below 0: earlier. */
    fun delaySubtitles(ms: Int) {}

    /** The sound comes so much later than its picture; below 0: earlier. */
    fun delaySound(ms: Int) {}

    /** False: it takes the style only when a video is opened. */
    fun setSubtitleStyle(style: SubtitleStyle): Boolean

    /** Empty while they are not known, or when the file has none. */
    fun chapters(): List<Chapter>

    /** The bytes of the whole video, where it is one file and that is known. */
    fun fileSize(): Long? = null

    /** After [open] it still says for a while what the video before was at. */
    val saysOldState: Boolean get() = false
}

internal enum class EngineState { STOPPED, OPENING, BUFFERING, ENDED, ERROR, PLAYING, PAUSED, OTHER }

/** What to open. The link and the headers can be credentials: never print them. */
internal class EngineVideo(
    /** An http(s) link, or the path of a file when [local]. */
    val url: String,
    val local: Boolean,
    /** Safe to send ([sanitizeHeaders]). */
    val headers: List<Pair<String, String>>,
    val startMs: Long,
    val style: SubtitleStyle,
    /** Subtitles in this language are shown from the start. Null: none. */
    val subtitleLanguage: String?,
)

/** A subtitle file: a link, or a path when [local]. */
internal class SubtitleFile(val url: String, val local: Boolean, val lang: String, val label: String?, val addon: String)

/** A track as the engine lists it. */
class PlayerTrack(
    /** Below 0: a line of the engine's own ("Disable"). */
    val id: Int,
    val name: String,
    val detail: String? = null,
    /** What the file says of it. Null: the engine has only the [name], and the language is read from that. */
    val info: SubtitleTrackInfo? = null,
    /** Of a sound track: how many channels it has (0: not known), and "E-AC3". */
    val channels: Int = 0,
    val format: String? = null,
) {
    val choice: TrackChoice get() = if (info != null) TrackChoice(info.language?.let(::languageCode), info.label) else TrackChoice(languageOfName(name), name)
}
