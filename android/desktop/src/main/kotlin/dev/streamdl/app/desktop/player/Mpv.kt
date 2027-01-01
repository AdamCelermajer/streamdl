package dev.streamdl.app.desktop.player

import com.sun.jna.Memory
import com.sun.jna.Pointer
import dev.streamdl.app.desktop.CrashLog
import dev.streamdl.app.desktop.Folders
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.desktop.Times
import dev.streamdl.app.desktop.player.linux.VideoDriver
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.Chapter
import dev.streamdl.app.player.isSecretHeader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue

/** A track of the open video. */
internal data class MpvTrack(
    val id: Int, val kind: String, val title: String?, val language: String?, val selected: Boolean,
    /** The file it was added from; null: it is in the video. */
    val file: String?, val codec: String?, val channels: Int?,
    val width: Int, val height: Int, val fps: Double,
    /** A cover, not a video. */
    val still: Boolean,
    /** Subtitles for what is said in another language only, and those that also tell of sounds. */
    val forced: Boolean = false, val hearing: Boolean = false,
)

/** What mpv does. A new one comes only when something of it changed; the place in the video is not in it ([Mpv.positionMs]). */
internal data class MpvState(
    /** The video this is said of ([Mpv.open]). */
    val video: Int = 0,
    /** Why there is no player at all: mpv could not be started, or has nothing to draw with. */
    val missing: String? = null,
    val loaded: Boolean = false,
    /** The first picture was shown (or the first sound was heard). */
    val started: Boolean = false,
    val seeking: Boolean = false,
    /** It ran out of what it had loaded. */
    val starved: Boolean = false,
    val paused: Boolean = false,
    val durationMs: Long = 0,
    val fileSize: Long? = null,
    val ended: Boolean = false,
    val failed: Boolean = false,
    val volume: Int = 100,
    val muted: Boolean = false,
    /** The sound output does not work: the film goes on without. */
    val silent: Boolean = false,
    val tracks: List<MpvTrack> = emptyList(),
    val chapters: List<Chapter> = emptyList(),
    /** Its pictures are brighter than ordinary ones. */
    val hdr: Boolean = false,
    /** The width of the picture by its height. 0: not known. */
    val shape: Double = 0.0,
)

/**
 * One mpv. It is used by a thread of its own alone: what is asked of it from outside waits in a
 * queue there, so no call holds anybody up, and closing it is safe at any moment. mpv tells of
 * changes; only the place in the video is asked for, now and then.
 */
internal class Mpv(
    /** Is told the handle of the window mpv has made for itself. */
    private val onWindow: ((Long) -> Unit)? = null,
) : AutoCloseable {
    private val now = MutableStateFlow(MpvState())
    val state: StateFlow<MpvState> = now

    /** Where the video was [at] a moment (ns), and how fast it goes on from there. */
    private class Place(val ms: Long, val speed: Float = 0f, val at: Long = System.nanoTime())

    @Volatile
    private var place = Place(0)

    /** Where the video is, or where it was just sent. */
    val positionMs: Long get() = place.run { ms + ((System.nanoTime() - at) / 1_000_000 * speed).toLong() }

    /** Loaded up to here; asked for only while [watched], while it waits for more, or near the end: then the next episode can begin to load. */
    @Volatile
    var loadedMs = 0L
        private set

    /** Somebody looks at [loadedMs]. */
    @Volatile
    var watched = false
        set(value) {
            field = value
            ask {}
        }

    /** Somebody wants to know [lineMs]. */
    @Volatile
    var asksForLine = false

    /** When the line of subtitles began that was seen last. */
    @Volatile
    var lineMs: Long? = null
        private set

    private val window = CompletableDeferred<Pair<Long, Map<String, String>>>()
    private val asked = ConcurrentLinkedQueue<() -> Unit>()
    private val stopped = CompletableDeferred<Unit>()

    // Only the thread of mpv sets these two; [lock]: it is not freed while it is woken up.
    private val lock = Any()
    private var mpv: Pointer? = null
    @Volatile
    private var closed = false

    private var videos = 0

    init {
        Thread(::run, "mpv").apply { isDaemon = true }.start()
    }

    /** It draws into the window [handle] from now on, with [options] of that surface's own. Nothing is played before. */
    fun drawInto(handle: Long, options: Map<String, String>) {
        window.complete(handle to options)
    }

    /** The same while it plays: it goes on in the other window. */
    fun moveInto(handle: Long, options: Map<String, String>) = ask {
        // Where nothing could be drawn mpv has given up the picture. (Its choice is still "auto" then: only a change of that is heard.)
        val isLost = !hidden && property("current-tracks/video/id") == null
        run("set", "vo", "null")
        run("set", "wid", handle.toString())
        for ((name, value) in options) if (name != "vo") run("set", name, value)
        run("set", "vo", options["vo"] ?: BASE.getValue("vo"))
        if (isLost) for (choice in listOf("no", "auto")) run("set", "vid", choice)
    }

    /** What it draws with now, as mpv calls it. */
    suspend fun drawsWith(): String? = CompletableDeferred<String?>().also { answer -> ask { answer.complete(property("current-gpu-context")) } }.let { withTimeoutOrNull(1000) { it.await() } }

    /** There is nothing it could draw with, now or later. */
    fun cannotDraw() {
        close()
        changed { it.copy(missing = "This computer's graphics cannot show videos.") }
    }

    private fun ask(what: () -> Unit) {
        synchronized(lock) {
            if (closed) return
            asked += what
            mpv?.let(LibMpv.instance::mpv_wakeup)
        }
    }

    private fun command(vararg args: String) = ask { run(*args) }
    private fun set(name: String, value: String) = command("set", name, value)

    /**
     * Opens [url] with these [options]. [headers] are safe to send (`sanitizeHeaders`); with a secret one among them no
     * redirect is followed: it would go along. Returns the number of the video.
     */
    fun open(url: String, headers: List<Pair<String, String>>, startMs: Long, options: Map<String, String>): Int {
        val number = ++videos
        ask {
            place = Place(startMs)
            speed = options["speed"]?.toFloat() ?: 1f
            loadedMs = 0
            lineMs = null
            file = OpenFile(number)
            changed { MpvState(video = number, volume = it.volume, muted = it.muted, silent = it.silent) }
            for ((name, value) in options) run("set", name, value)
            // (One by one: a comma would end a header in a list.)
            run("change-list", "http-header-fields", "clr", "")
            for ((name, value) in headers) run("change-list", "http-header-fields", "append", "$name: $value")
            val secret = headers.any { isSecretHeader(it.first) }
            for ((name, value) in if (secret) NO_REDIRECTS else REDIRECTS) run("set", name, value)
            run("set", "start", if (startMs > 0) seconds(startMs) else "none")
            run("set", "pause", "no")
            run("loadfile", url)
        }
        return number
    }

    fun stop() = command("stop")
    fun setPaused(paused: Boolean) = set("pause", if (paused) "yes" else "no")

    /** [exact]: to the very moment, which takes longer: all pictures since the last whole one are decoded. */
    fun seekTo(ms: Long, exact: Boolean) {
        place = Place(ms)
        ask {
            // A server that cannot do it: mpv only goes where it has loaded the video, and says itself where it is.
            file.jumping = property("seekable") != "no"
            place = Place(if (file.jumping) ms else maxOf(askPlace() ?: 0, 1))
            Times.mark("jump asked for")
            run("seek", seconds(ms), if (exact) "absolute+exact" else "absolute+keyframes")
        }
    }

    fun setVolume(percent: Int) = set("volume", percent.coerceIn(0, 100).toString())
    fun setMuted(muted: Boolean) = set("mute", if (muted) "yes" else "no")
    fun setSpeed(speed: Float) = ask {
        this.speed = speed
        run("set", "speed", speed.toString())
    }

    fun selectAudio(id: Int) = set("aid", id.toString())
    fun selectSubtitle(id: Int) = set("sid", if (id < 0) "no" else id.toString())

    /** It was fetched, but for mpv it is a file of this computer, and such a one may name any other: it is told to open no other. */
    fun addSubtitle(path: String, title: String, language: String) = ask {
        run("set", "access-references", "no")
        run("sub-add", path, "select", title, language)
    }

    /** Whether the video can be seen, as far as that is known: only then dropped pictures mean something. */
    fun setInSight(inSight: Boolean) {
        quality.inSight = inSight
    }

    @Volatile
    private var hidden = false

    /** Nobody can see it: no picture is decoded or drawn, and the sound goes on. */
    fun setHidden(hidden: Boolean) {
        if (hidden == this.hidden) return
        this.hidden = hidden
        set("vid", if (hidden) "no" else "auto")
    }

    /** What it draws into has [width] x [height] points of the screen. */
    fun setSize(width: Int, height: Int) {
        quality.size = width to height
    }

    /** Its place on the screen changes: some pictures will be dropped for that. */
    fun disturbed() {
        quality.disturbed = true
    }

    private var onInput: ((String, List<String>) -> Unit)? = null

    /** The mouse and [keys] of mpv's own window go to [to]: "size" and "mouse" with two numbers, "key" with its name and state. Any thread. */
    fun takeInput(keys: Set<String>, to: (String, List<String>) -> Unit) = ask {
        onInput = to
        val lib = LibMpv.instance
        mpv?.let { for ((id, name) in listOf(MOUSE to "mouse-pos", SIZE to "osd-dimensions")) lib.mpv_observe_property(it, id, name, LibMpv.FORMAT_NODE) }
        for (key in keys) run("keybind", key, "script-binding main/$key")
    }

    /** Shows a picture (BGRA) over the video. [pixels] have to stay as they are until it was [read]. (On mpv's thread.) */
    fun overlay(id: Int, x: Int, y: Int, pixels: Pointer, width: Int, height: Int, stride: Int, read: () -> Unit) = ask {
        mpv?.let { LibMpv.instance.mpv_command(it, arrayOf("overlay-add", "$id", "$x", "$y", "&${Pointer.nativeValue(pixels)}", "0", "bgra", "$width", "$height", "$stride", null)) }
        read()
    }

    fun removeOverlay(id: Int) = command("overlay-remove", "$id")

    fun setAll(options: Map<String, String>) = options.forEach(::set)

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            window.cancel()
            mpv?.let(LibMpv.instance::mpv_wakeup)
        }
    }

    /** Returns when mpv is gone, some time after [close]. */
    suspend fun gone() = stopped.await()

    private fun seconds(ms: Long) = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    // ---- Its own thread ----------------------------------------------------------------------

    private class OpenFile(val number: Int) {
        /** mpv has begun with it: what it says is not of the one before. */
        var begun = false
        var error = false

        /** Sent to another place, and not there yet. */
        var jumping = false

        /** What mpv calls its duration is one. */
        var hasLength = false
    }

    private var file = OpenFile(0)
    private var speed = 1f
    private val number = Memory(8)
    private val node = Memory(LibMpv.NODE_SIZE)
    private val quality = VideoQuality(Platform.current.settings("player"), ::property) { options -> for ((name, value) in options) run("set", name, value) }

    private fun changed(change: (MpvState) -> MpvState) {
        now.value = change(now.value)
    }

    private fun run() {
        try {
            val lib = LibMpv.instance
            if (Os.current == Os.LINUX) VideoDriver.use()
            val made = lib.mpv_create() ?: error("mpv cannot start")
            for ((name, value) in BASE) lib.mpv_set_option_string(made, name, value)
            Times.mark("mpv there")
            try {
                if (start(lib, made)) loop(lib, made)
            } finally {
                // (Also after an error: else it would play on, with nobody to stop it.)
                synchronized(lock) {
                    closed = true
                    mpv = null
                }
                // (Can take a moment with a server that does not answer.)
                lib.mpv_terminate_destroy(made)
            }
        } catch (e: LinkageError) {
            CrashLog.write("mpv", e)
            changed { it.copy(missing = MISSING) }
        } catch (e: IllegalStateException) {
            CrashLog.write("mpv", e)
            changed { it.copy(missing = MISSING) }
        } finally {
            stopped.complete(Unit)
        }
    }

    /** False: it was closed before there was a window. */
    private fun start(lib: LibMpv, made: Pointer): Boolean {
        val (handle, options) = runCatching { kotlinx.coroutines.runBlocking { window.await() } }.getOrNull() ?: return false
        lib.mpv_set_option_string(made, "wid", handle.toString())
        for ((name, value) in options + DEVELOPER) lib.mpv_set_option_string(made, name, value)
        if (lib.mpv_initialize(made) < 0) error("mpv cannot start")
        FilmBytes.opener?.let { lib.mpv_stream_cb_add_ro(made, "streamdl", null, it) }
        Watched.entries.forEach { lib.mpv_observe_property(made, it.ordinal.toLong(), it.property, it.format) }
        lib.mpv_hook_add(made, 0, "on_preloaded", 0)
        Times.mark("mpv ready")
        synchronized(lock) { if (!closed) mpv = made }
        return mpv != null
    }

    private fun loop(lib: LibMpv, made: Pointer) {
        while (!closed) {
            // It sleeps until something happens; the place in the video moves by itself.
            var wait = now.value.run { if (!started || paused || ended) -1.0 else if (watched || starved || seeking || asksForLine || sound.doubts) WATCHED_S else ALONE_S }
            if (onWindow != null && ownWindow == 0L) wait = 0.02
            if (asked.isNotEmpty()) wait = 0.0
            while (true) {
                val event = lib.mpv_wait_event(made, wait)
                if (event.getInt(0) == LibMpv.EVENT_NONE) break
                if (event.getInt(0) == LibMpv.EVENT_SHUTDOWN) return
                on(event)
                wait = 0.0
            }
            while (!closed) (asked.poll() ?: break)()
            if (closed) return
            if (onWindow != null && ownWindow == 0L) findWindow()
            if (file.begun) look()
        }
    }

    private fun on(event: Pointer) {
        when (event.getInt(0)) {
            LibMpv.EVENT_START_FILE -> file.begun = true
            // It knows the tracks, and waits here before it makes what decodes and draws them.
            LibMpv.EVENT_HOOK -> try {
                atOnce = true
                quality.opened(tracks())
            } finally {
                atOnce = false
                mpv?.let { LibMpv.instance.mpv_hook_continue(it, event.getPointer(16).getLong(8)) }
            }
            LibMpv.EVENT_FILE_LOADED -> {
                file.error = false
                // (mpv tells of the tracks a little later.)
                changed { it.copy(loaded = true, fileSize = property("file-size")?.toLongOrNull(), tracks = tracks()) }
                lasts(double("duration") ?: 0.0)
            }
            LibMpv.EVENT_PLAYBACK_RESTART -> {
                if (property("seeking") != "yes") file.jumping = false
                if (now.value.started) Times.mark("picture after a jump")
                if (file.begun && !now.value.started) {
                    Times.mark("first picture")
                    changed { it.copy(started = true) }
                }
            }
            LibMpv.EVENT_VIDEO_RECONFIG -> {
                findWindow()
                if (file.begun) quality.fitColours()
                if (file.begun) property("video-params/gamma")?.let { gamma -> changed { it.copy(hdr = gamma == "pq" || gamma == "hlg") } }
                if (file.begun) shape()?.let { shape -> changed { it.copy(shape = shape) } }
            }
            LibMpv.EVENT_END_FILE -> if (file.begun && event.getPointer(16).getInt(0) == LibMpv.END_ERROR) file.error = true
            LibMpv.EVENT_CLIENT_MESSAGE -> {
                val data = event.getPointer(16)
                val words = data.getPointer(8).getPointerArray(0, data.getInt(0)).map { it.getString(0, "UTF-8") }
                if (words.size >= 3 && words[0] == "key-binding") onInput?.invoke("key", words.subList(1, 3))
            }
            LibMpv.EVENT_PROPERTY_CHANGE -> {
                val data = event.getPointer(16)
                if (event.getLong(8) >= MOUSE) {
                    val of = if (data.getInt(8) == LibMpv.FORMAT_NODE) LibMpv.read(data.getPointer(16)) as? Map<*, *> else null
                    if (of != null) if (event.getLong(8) == MOUSE) onInput?.invoke("mouse", listOf("${of["x"]}", "${of["y"]}")) else onInput?.invoke("size", listOf("${of["w"]}", "${of["h"]}"))
                    return
                }
                val value = if (data.getInt(8) == LibMpv.FORMAT_NONE) null else data.getPointer(16)
                Watched.entries.getOrNull(event.getLong(8).toInt())?.let { onChange(it, value) }
            }
        }
    }

    /** A live stream has a duration for mpv, too: as much of it as has come so far, and it grows. That is none. */
    private fun lasts(seconds: Double) {
        if (file.begun && !file.hasLength && seconds > 0) {
            file.hasLength = property("seekable") == "yes" && property("partially-seekable") != "yes" || seconds > (double("demuxer-cache-time") ?: 0.0) + 2
        }
        changed { it.copy(durationMs = if (file.hasLength) (seconds * 1000).toLong() else 0) }
    }

    private fun shape(): Double? {
        val width = double("video-params/dw") ?: return null
        val height = double("video-params/dh")?.takeIf { it > 0 } ?: return null
        return if ((double("video-params/rotate") ?: 0.0) % 180 == 90.0) height / width else width / height
    }

    private var ownWindow = 0L

    private fun findWindow() {
        val tell = onWindow ?: return
        val handle = property("window-id")?.toLongOrNull() ?: return
        if (handle == ownWindow) return
        ownWindow = handle
        tell(handle)
    }

    private fun onChange(what: Watched, value: Pointer?) {
        val yes = value != null && what.format == LibMpv.FORMAT_FLAG && value.getInt(0) != 0
        fun number() = if (value != null && what.format == LibMpv.FORMAT_DOUBLE) value.getDouble(0) else 0.0
        when (what) {
            Watched.PAUSE -> changed { it.copy(paused = yes) }
            Watched.STARVED -> changed { it.copy(starved = yes) }
            Watched.SEEKING -> changed { it.copy(seeking = yes) }
            Watched.ENDED -> changed { it.copy(ended = yes && it.started) }
            Watched.DURATION -> lasts(number())
            Watched.VOLUME -> changed { it.copy(volume = Math.round(number()).toInt()) }
            Watched.MUTED -> changed { it.copy(muted = yes) }
            // (A list of addresses can have gone on to the next one: it failed when nothing is left.)
            Watched.IDLE -> if (yes && file.begun && file.error) changed { it.copy(failed = true, started = false) }
            Watched.TRACKS -> if (file.begun) changed { it.copy(tracks = tracks()) }
            Watched.OUTPUTS -> soundAgain()
            Watched.CHAPTERS -> if (file.begun) changed { it.copy(chapters = chapters()) }
        }
    }

    private fun askPlace(): Long? = double("time-pos")?.let { (it * 1000).toLong().coerceAtLeast(0) }

    /** What moves by itself. */
    private fun look() {
        val state = now.value
        if (!state.started) return
        val playing = !state.paused && !state.seeking && !state.starved && !state.ended
        if (!file.jumping) askPlace()?.let { place = Place(it, if (playing) speed else 0f) }
        val isNearEnd = state.durationMs > 0 && place.ms > state.durationMs - NEAR_END_MS
        if (watched || state.starved || state.seeking || isNearEnd) loadedMs = double("demuxer-cache-time")?.let { (it * 1000).toLong() } ?: 0
        if (asksForLine) double("sub-start")?.let { lineMs = (it * 1000).toLong() }
        quality.look(playing)
        if (!state.silent) lookAtSound(playing && !file.jumping)
    }

    private val sound = SoundRule()

    /** The outputs it chooses from, to go back to. */
    private var outputs = ""

    private fun lookAtSound(steady: Boolean) {
        when (sound.look(System.nanoTime() / 1_000_000, steady, double("time-pos"), double("audio-pts")) { (double("demuxer-cache-duration") ?: 0.0) > MORE_S }) {
            SoundRule.Act.NOTHING -> Unit
            SoundRule.Act.AGAIN -> run("ao-reload")
            SoundRule.Act.WITHOUT -> {
                outputs = property("ao").orEmpty()
                run("set", "ao", "null")
                changed { it.copy(silent = true) }
            }
        }
    }

    /** There is another output now, or another is the usual one. */
    private fun soundAgain() {
        if (!now.value.silent) return
        sound.forget()
        run("set", "ao", outputs)
        changed { it.copy(silent = false) }
    }

    private fun tracks(): List<MpvTrack> = list("track-list").mapNotNull { of ->
        fun number(what: String) = (of[what] as? Number)?.toInt()
        MpvTrack(
            number("id") ?: return@mapNotNull null, of["type"] as? String ?: "", of["title"] as? String, of["lang"] as? String, of["selected"] == true,
            of["external-filename"] as? String, of["codec"] as? String, number("demux-channel-count"),
            number("demux-w") ?: 0, number("demux-h") ?: 0, (of["demux-fps"] as? Number)?.toDouble() ?: 0.0,
            still = of["albumart"] == true || of["image"] == true,
            forced = of["forced"] == true, hearing = of["hearing-impaired"] == true,
        )
    }

    private fun chapters(): List<Chapter> = list("chapter-list").map { of ->
        Chapter((((of["time"] as? Number)?.toDouble() ?: 0.0) * 1000).toLong(), of["title"] as? String)
    }

    /** All of it at once: each question waits until mpv has a moment, and a film can have hundreds of answers. */
    private fun list(name: String): List<Map<*, *>> {
        val lib = LibMpv.instance
        if (lib.mpv_get_property(mpv ?: return emptyList(), name, LibMpv.FORMAT_NODE, node) < 0) return emptyList()
        return try {
            (LibMpv.read(node) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        } finally {
            lib.mpv_free_node_contents(node)
        }
    }

    /** While mpv waits for this thread: what is only queued could come after it has gone on. */
    private var atOnce = false

    /** A command for mpv. (Else an answer is not waited for; none is needed.) */
    private fun run(vararg args: String) {
        val mpv = mpv ?: return
        if (atOnce) LibMpv.instance.mpv_command(mpv, arrayOf(*args, null)) else LibMpv.instance.mpv_command_async(mpv, 0, arrayOf(*args, null))
    }

    private fun double(name: String): Double? {
        val mpv = mpv ?: return null
        return if (LibMpv.instance.mpv_get_property(mpv, name, LibMpv.FORMAT_DOUBLE, number) >= 0) number.getDouble(0) else null
    }

    private fun property(name: String): String? {
        val lib = LibMpv.instance
        val text = lib.mpv_get_property_string(mpv ?: return null, name) ?: return null
        return try {
            text.getString(0, "UTF-8")
        } finally {
            lib.mpv_free(text)
        }
    }

    /** What mpv tells of by itself. */
    private enum class Watched(val property: String, val format: Int) {
        PAUSE("pause", LibMpv.FORMAT_FLAG),
        STARVED("paused-for-cache", LibMpv.FORMAT_FLAG),
        SEEKING("seeking", LibMpv.FORMAT_FLAG),
        ENDED("eof-reached", LibMpv.FORMAT_FLAG),
        DURATION("duration", LibMpv.FORMAT_DOUBLE),
        VOLUME("volume", LibMpv.FORMAT_DOUBLE),
        MUTED("mute", LibMpv.FORMAT_FLAG),
        IDLE("idle-active", LibMpv.FORMAT_FLAG),
        TRACKS("track-list", LibMpv.FORMAT_NONE),
        CHAPTERS("chapter-list", LibMpv.FORMAT_NONE),
        OUTPUTS("audio-device-list", LibMpv.FORMAT_NONE),
    }

    private companion object {
        /** Numbers of what is observed beside [Watched]. */
        const val MOUSE = 100L
        const val SIZE = 101L

        const val MISSING = "The player is missing."

        /** How often it is asked where the video is, and how it goes: when somebody looks at that, and else. */
        const val WATCHED_S = 0.25
        const val ALONE_S = StepRule.WINDOW_MS / 1000.0

        /** So much (s) is there to be played: it is not for want of that that nothing is heard. */
        const val MORE_S = 0.5

        /** The next episode is looked for that long before the end. */
        const val NEAR_END_MS = 5 * 60_000L

        /** What an addon links to opens nothing but itself: no file on this computer, no other film. */
        const val WHITELIST = "protocol_whitelist=[http,https,httpproxy,tcp,tls,crypto,data]"

        /** (Two ways lead to a server, FFmpeg's own and, on Windows, libcurl; and FFmpeg asks for the pieces of a playlist by itself.) */
        val REDIRECTS = mapOf("curl-max-redirects" to "16", "stream-lavf-o" to "", "demuxer-lavf-o" to WHITELIST)
        val NO_REDIRECTS = mapOf("curl-max-redirects" to "0", "stream-lavf-o" to "max_redirects=0", "demuxer-lavf-o" to "$WHITELIST,max_redirects=0")

        val BASE = mapOf(
            // Nothing of mpv's own on the screen: no scripts (each would be a thread), no text, no mouse.
            "ytdl" to "no", "load-stats-overlay" to "no", "load-console" to "no", "load-select" to "no", "load-positioning" to "no",
            "load-commands" to "no", "load-auto-profiles" to "no", "load-context-menu" to "no",
            "osd-level" to "0", "input-cursor" to "no", "cursor-autohide" to "no",
            "load-unsafe-playlists" to "no", "autoload-files" to "no", "ordered-chapters" to "no",
            // A server has to be the one its address says. (Not every build of mpv looks at that by itself.)
            "tls-verify" to "yes",
            "vo" to "gpu-next,gpu",
            // (The app alone says when the screen stays on: Awake.)
            "stop-screensaver" to "no",
            // Pictures stay in the memory of the graphics card, from the decoder to the screen. More than one
            // thread would not make the card's decoder faster, but keep more pictures.
            "hwdec" to "auto-safe", "hwdec-threads" to "1",
            // The film's own brightness values will do: measuring each picture costs more than all the rest of the drawing.
            "hdr-compute-peak" to "no",
            // Subtitles of a disc are as white in an HDR film as those in words. (mpv's own way makes them grey.)
            "image-subs-hdr-peak" to "sdr",
            "gpu-shader-cache-dir" to Folders.cache.resolve("shaders").path,
            "keep-open" to "yes", "force-window" to "yes", "audio-display" to "no",
            // To the picture at hand; the exact moment is asked for where it matters.
            "hr-seek" to "no",
            // Without a loudspeaker the picture is still there.
            "audio-fallback-to-null" to "yes",
            "audio-client-name" to "StreamDL",
        )

        /** `-Dstreamdl.vo=x11`, `-Dstreamdl.mpv=name=value;name=value`: other options, to measure what they do. */
        val DEVELOPER: Map<String, String> = (System.getProperty("streamdl.vo")?.let { "vo=$it;" }.orEmpty() + System.getProperty("streamdl.mpv").orEmpty()).split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    }
}

/** Reads the player from the disk, which the first video would wait for. (It is missing: that video says so.) */
internal fun loadPlayer() {
    runCatching {
        LibMpv.instance
        FilmBytes.opener
    }
}
