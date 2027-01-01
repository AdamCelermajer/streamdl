package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Memory
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.Chapter
import dev.streamdl.app.player.EngineState
import dev.streamdl.app.player.EngineVideo
import dev.streamdl.app.player.PlaybackEngine
import dev.streamdl.app.player.PlayerTrack
import dev.streamdl.app.player.SubtitleFile
import dev.streamdl.app.player.SubtitleKind
import dev.streamdl.app.player.SubtitleStyle
import dev.streamdl.app.player.SubtitleTrackInfo
import dev.streamdl.app.player.isSecretHeader
import dev.streamdl.app.player.languageCode
import dev.streamdl.app.player.languageName
import dev.streamdl.app.player.subtitleKind
import dev.streamdl.app.torrents.isTorrentAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/** How large subtitles are, before the size that was chosen for them; and in the small window, where they could not be read. */
internal const val TEXT_SIZE = "38"
internal const val TEXT_SIZE_SMALL = "54"

/** [Mpv] for one video of an open player. The next episode has an engine of its own on the same mpv. */
internal class MpvEngine(private val mpv: Mpv, private val languages: List<String>, private val scope: CoroutineScope) : PlaybackEngine {
    private var video = 0
    private var disposed = false

    /** What mpv says of this video; that it is opened as long as it speaks of another. */
    private val now: MpvState get() = mpv.state.value.let { if (it.video == video && !disposed) it else MpvState(volume = it.volume, muted = it.muted, silent = it.silent) }

    override fun open(video: EngineVideo) {
        if (disposed) return
        forget()
        chosenLanguage = video.subtitleLanguage?.let(::languageCode)
        val options = HashMap<String, String>(if (video.local) FILE else NETWORK)
        if (!video.local) options["network-timeout"] = if (isTorrentAddress(video.url)) "75" else "30"
        options["alang"] = languages.joinToString(",")
        options["slang"] = chosenLanguage.orEmpty()
        options["sid"] = if (chosenLanguage == null) "no" else "auto"
        // (Not one in another language, which the file shows by itself.)
        options["subs-fallback"] = "no"
        // (Who chose a language wants all that is said, also where the sound is in it. mpv would take the track with the foreign speech only.)
        options["subs-fallback-forced"] = "no"
        options["aid"] = "auto"
        options += styled(video.style)
        rate = 1f
        loadedAt = 0
        torrent = isTorrentAddress(video.url)
        fun open(url: String, headers: List<Pair<String, String>>, more: Map<String, String> = emptyMap()) {
            this.video = mpv.open(url, headers, video.startMs, options + more + ("speed" to rate.toString()))
        }
        fun openByItself() {
            if (video.local || video.headers.none { isSecretHeader(it.first) }) return open(video.url, video.headers)
            this.video = 0
            mpv.stop()
            checking = scope.launch { SecretHeaders.check(video.url, video.headers).let { open(it.url, it.headers) } }
        }
        checking?.cancel()
        FilmBytes.stop(film)
        film = if (video.local) 0 else FilmBytes.open(video.url, video.headers)
        this.openByItself = ::openByItself
        if (film == 0L) return openByItself()
        // (mpv does not know that it comes from the net: a list in the place of the film could name files of this computer.)
        open(FilmBytes.address(film), emptyList(), mapOf("access-references" to "no"))
    }

    private var checking: Job? = null
    private var film = 0L
    private var openByItself: (() -> Unit)? = null
    private var rate = 1f

    override fun play() = whileOpen { mpv.setPaused(false) }
    override fun pause() = whileOpen { mpv.setPaused(true) }
    override fun stop() = whileOpen {
        FilmBytes.stop(film)
        mpv.stop()
    }

    override fun dispose() {
        if (disposed) return
        FilmBytes.stop(film)
        mpv.stop()
        disposed = true
        checking?.cancel()
        forget()
    }

    private inline fun whileOpen(what: () -> Unit) {
        if (!disposed) what()
    }

    /** A step lands on the moment that was meant; a leap to another part of the video on the picture that is there at once. */
    override fun seekTo(ms: Long) = whileOpen { mpv.seekTo(ms, exact = abs(ms - mpv.positionMs) <= STEP_MS) }
    override fun positionMs(): Long = if (now.video == video && video != 0) mpv.positionMs else 0
    override fun durationMs(): Long = now.durationMs
    override fun isLoaded(): Boolean = now.let { it.started && it.durationMs > 0 && mpv.loadedMs >= it.durationMs - LOADED_MS }

    override fun state(): EngineState {
        showWanted()
        sharpen()
        if (now.failed && FilmBytes.isPlaylist(film)) {
            film = 0
            openByItself?.invoke()
        }
        val now = now
        return when {
            now.failed || now.missing != null || isStuck() -> EngineState.ERROR
            now.ended -> EngineState.ENDED
            !now.started -> EngineState.OPENING
            now.paused -> EngineState.PAUSED
            now.starved || now.seeking -> EngineState.BUFFERING
            else -> EngineState.PLAYING
        }
    }

    private var torrent = false
    private var loaded = 0L
    private var loadedAt = 0L

    /** mpv asks a server that has gone silent again and again, for ever. (A torrent may be slow, and shows what it does.) */
    private fun isStuck(): Boolean {
        val more = mpv.loadedMs
        if (torrent || !waitsForMore() || more != loaded || loadedAt == 0L) {
            loaded = more
            loadedAt = monotonicMillis()
        }
        return monotonicMillis() - loadedAt > STUCK_MS
    }

    override fun isPlaying(): Boolean = now.let { it.started && !it.paused && !it.ended && !it.failed }
    override fun waitsForMore(): Boolean = now.let { isPlaying() && it.starved || it.started && it.seeking }
    override fun hasPicture(): Boolean = now.tracks.any { it.kind == "video" && !it.still }
    override fun setRate(rate: Float) = whileOpen {
        this.rate = rate
        mpv.setSpeed(rate)
    }
    override fun chapters(): List<Chapter> = now.chapters
    override fun fileSize(): Long? = now.fileSize

    override fun setSubtitleStyle(style: SubtitleStyle): Boolean {
        whileOpen { mpv.setAll(styled(style)) }
        return true
    }

    private fun styled(style: SubtitleStyle) = mapOf(
        // (Older ones of mpv begin with a larger one.)
        "sub-font-size" to TEXT_SIZE,
        "sub-scale" to style.size.scale.toString(),
        "sub-border-style" to if (style.background) "opaque-box" else "outline-and-shadow",
        "sub-back-color" to if (style.background) "#B3000000" else "#00000000",
    )

    // ---- Tracks ------------------------------------------------------------------------------

    override fun audioTracks(): List<PlayerTrack> {
        val tracks = now.tracks.filter { it.kind == "audio" }
        return tracks.zip(soundNames(tracks)).map { (track, name) ->
            PlayerTrack(track.id, name.first, name.second, SubtitleTrackInfo(track.language, track.language?.let(::languageName), track.title, addon = null))
        }
    }

    override fun currentAudio(): Int = now.tracks.firstOrNull { it.kind == "audio" && it.selected }?.id ?: -1
    override fun selectAudio(id: Int) = whileOpen { mpv.selectAudio(id) }

    /** A subtitle file that can be shown; it is fetched when it is. [id]: above all of mpv's own. */
    private class Offered(val id: Int, val file: SubtitleFile) {
        var path: String? = null
        var fetched: File? = null
        var compared = false
        var dead = false
    }

    private val offered = ArrayList<Offered>()
    private var chosenLanguage: String? = null

    /** The one to be shown once the video is there and its own subtitles are known. */
    private var wanted: Offered? = null
    private var fetching: Job? = null

    /** What was chosen last; null: what mpv shows by itself. */
    private var shown: Int? = null

    /** The same before the one that is being fetched. */
    private var before: Int? = null

    /** The one in this language that was to be shown is not to be had: the next that is offered takes its place. */
    private var missing: String? = null

    private fun forget() {
        fetching?.cancel()
        comparing?.cancel()
        alike = emptyList()
        compared = 0
        val files = offered.mapNotNull { it.fetched }
        offered.clear()
        wanted = null
        shown = null
        missing = null
        files.forEach(File::delete)
    }

    override fun addSubtitle(file: SubtitleFile, select: Boolean) {
        if (disposed) return
        val new = Offered(OFFERED + offered.size, file).also { if (file.local) it.path = file.url }
        offered += new
        if (select || missing == languageCode(file.lang)) wanted = new
        showWanted()
    }

    private fun showWanted() {
        val file = wanted ?: return
        if (!now.loaded) return
        wanted = null
        if (shown != null) return
        // The video has them itself: those fit it best.
        if (inside().any { it.selected && !it.forced && it.language?.let(::languageCode) == chosenLanguage }) return
        select(file.id, byItself = true)
    }

    /** The files that could take the place of the pictures that are shown, each with what is known of its times. */
    private var alike: List<Pair<Offered, SameTimes>> = emptyList()
    private var comparing: Job? = null
    private var compared = 0

    /** Subtitles that are pictures give way to text: to that in the video, or to a file that has the same times. */
    private fun sharpen() {
        val pictures = inside().firstOrNull { it.selected }?.takeIf { it.isPicture && shown == null && now.loaded }
        mpv.asksForLine = pictures != null && alike.isNotEmpty()
        if (pictures == null) return
        textInstead(pictures, now.tracks)?.let { return mpv.selectSubtitle(it.id) }
        if (pictures.forced) return
        if (alike.isEmpty()) return compareMore(pictures.language?.let(::languageCode) ?: return)
        val line = mpv.lineMs ?: return
        alike = alike.filter { (_, times) -> times.line(line) != false }
        alike.firstOrNull { (_, times) -> times.line(line) == true }?.let { (file, _) -> selectSubtitle(file.id) }
    }

    /** The next few files in this language are read. Those of an addon that answers late get their turn as well. */
    private fun compareMore(language: String) {
        if (comparing?.isActive == true || compared >= MOST_COMPARED) return
        val files = offered.filter { !it.compared && languageCode(it.file.lang) == language && kindOf(it.file) != SubtitleKind.Foreign }
            .sortedBy { kindOf(it.file) != null }.take(AT_ONCE)
        if (files.isEmpty()) return
        files.forEach { it.compared = true }
        compared += files.size
        comparing = scope.launch {
            alike = files.mapNotNull { one ->
                if (one.path == null) one.path = SubtitleFetch.get(one.file)?.also { one.fetched = it }?.path
                one.path?.let { path -> withContext(Dispatchers.IO) { runCatching { SameTimes.of(File(path)) }.getOrNull() } }?.let { one to it }
            }
        }
    }

    private fun kindOf(file: SubtitleFile) = subtitleKind(file.label) ?: subtitleKind(file.lang)

    private fun inside() = now.tracks.filter { it.kind == "sub" && it.file == null }

    override fun subtitleTracks(): List<PlayerTrack> =
        inside().map {
            val kind = if (it.forced) SubtitleKind.Foreign else if (it.hearing) SubtitleKind.Hearing else subtitleKind(it.title)
            it.id to SubtitleTrackInfo(it.language?.let(::languageCode), it.language?.let(::languageName), it.title, addon = null, kind)
        }
            .plus(offered.map {
                it.id to SubtitleTrackInfo(languageCode(it.file.lang), languageName(it.file.lang), it.file.label, it.file.addon.ifBlank { "Subtitle addon" }, kindOf(it.file))
            })
            .map { (id, info) -> PlayerTrack(id, info.languageName ?: "Track $id", null, info) }

    override val takesAllSubtitles: Boolean get() = true
    override fun currentSubtitle(): Int = shown ?: inside().firstOrNull { it.selected }?.id ?: -1

    override fun selectSubtitle(id: Int) = select(id, byItself = false)

    private fun select(id: Int, byItself: Boolean) {
        if (disposed) return
        if (fetching?.isActive != true) before = shown
        fetching?.cancel()
        missing = null
        shown = id
        val file = offered.firstOrNull { it.id == id } ?: return mpv.selectSubtitle(id)
        val there = now.tracks.firstOrNull { it.kind == "sub" && it.file != null && it.file == file.path }
        if (there != null) return mpv.selectSubtitle(there.id)
        fetching = scope.launch {
            val path = file.path ?: SubtitleFetch.get(file.file)?.also { file.fetched = it }?.path
            when {
                shown != id || disposed -> Unit
                path == null -> {
                    // What is there stays.
                    shown = before
                    file.dead = true
                    if (byItself) languageCode(file.file.lang).let { language ->
                        wanted = offered.firstOrNull { !it.dead && languageCode(it.file.lang) == language }
                        if (wanted == null) missing = language
                    }
                }
                else -> {
                    file.path = path
                    mpv.addSubtitle(path, file.file.label.orEmpty(), languageCode(file.file.lang))
                }
            }
        }
    }

    private companion object {
        const val OFFERED = 1000
        const val STEP_MS = 65_000L

        /** So many files are compared with the subtitles of the video at a time, and altogether. */
        const val AT_ONCE = 4
        const val MOST_COMPARED = 16

        /** Long enough for one that is asked a second time. */
        const val STUCK_MS = 45_000L

        /** So little may be missing at the end. */
        const val LOADED_MS = 1_000L

        /** A file on the disk is read as it is played, 4 s ahead: a slow disk may make a pause. Next to nothing is kept of it. */
        val FILE = mapOf(
            "cache" to "no", "demuxer-readahead-secs" to "4", "demuxer-max-bytes" to "64MiB", "demuxer-max-back-bytes" to "16MiB",
            "access-references" to "no",
        )

        /**
         * Two minutes ahead, or of the largest films (80 Mbit/s) 16 s, and of those 10 s behind: a step back is not loaded again.
         * (What is not needed ahead is not given to the part behind, so that a small film takes little memory.) Where memory is
         * short about half of it: there the rest of the computer would become slow.
         */
        val NETWORK = mapOf(
            "cache" to "yes", "cache-secs" to "120", "demuxer-donate-buffer" to "no",
            "demuxer-max-bytes" to if (Memory.isShort) "96MiB" else "160MiB", "demuxer-max-back-bytes" to if (Memory.isShort) "32MiB" else "96MiB",
            "access-references" to "yes",
        )
    }
}
