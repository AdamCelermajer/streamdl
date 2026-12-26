package dev.streamdl.app.desktop.player

import com.sun.jna.Pointer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** A track of the open video. */
internal data class MpvTrack(val id: Int, val kind: String, val title: String?, val language: String?, val selected: Boolean)

/** What the player does right now. */
internal data class MpvState(
    /** The first picture was shown. */
    val started: Boolean = false,
    /** It waits for the network, or looks for the place it was sent to. */
    val waiting: Boolean = true,
    val paused: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** Loaded up to here. */
    val loadedMs: Long = 0,
    val ended: Boolean = false,
    val failed: Boolean = false,
    val volume: Int = 100,
    val muted: Boolean = false,
    val tracks: List<MpvTrack> = emptyList(),
)

/**
 * One mpv that draws into the window with the handle [window]. All calls return at once: a thread of
 * its own waits for mpv and keeps [state].
 */
internal class Mpv(window: Long, forSurface: Map<String, String> = emptyMap(), private val onWindow: (Long) -> Unit = {}) : AutoCloseable {
    private val lib = LibMpv.instance
    private val mpv: Pointer = lib.mpv_create() ?: error("mpv cannot start")
    private val closed = AtomicBoolean(false)
    private val now = MutableStateFlow(MpvState())
    val state: StateFlow<MpvState> = now

    init {
        val options = mapOf(
            "wid" to window.toString(),
            // Nothing of the user's own mpv, no scripts, no keys, nothing written on the video.
            "config" to "no", "load-scripts" to "no", "ytdl" to "no", "osc" to "no", "osd-level" to "0",
            "input-default-bindings" to "no", "input-vo-keyboard" to "no", "input-cursor" to "no",
            // (Its messages have addresses in them.)
            "terminal" to "no",
            "vo" to (System.getProperty("streamdl.vo") ?: "gpu-next,gpu"),
            "hwdec" to "auto-safe",
            // HDR goes to a screen that can show it; else its colours are fitted to the screen.
            "target-colorspace-hint" to "yes",
            "keep-open" to "yes", "idle" to "yes", "force-window" to "yes",
            "cache" to "yes", "demuxer-max-bytes" to "150MiB", "demuxer-max-back-bytes" to "50MiB",
            "audio-client-name" to "StreamDL", "sub-auto" to "no",
        ) + forSurface
        for ((name, value) in options) lib.mpv_set_option_string(mpv, name, value)
        val result = lib.mpv_initialize(mpv)
        if (result < 0) {
            lib.mpv_terminate_destroy(mpv)
            error("mpv cannot start ($result)")
        }
        Thread(::watch, "mpv").apply { isDaemon = true }.start()
    }

    private fun command(vararg args: String) {
        // (Closing it frees it: no call may be under way then.)
        synchronized(this) { if (!closed.get()) lib.mpv_command_async(mpv, 0, arrayOf(*args, null)) }
    }

    private fun set(name: String, value: String) = command("set", name, value)

    /** [headers] are safe to send (`sanitizeHeaders`). */
    fun open(url: String, headers: List<Pair<String, String>>, startMs: Long) {
        now.value = MpvState(volume = now.value.volume, muted = now.value.muted)
        set("http-header-fields", "")
        for ((name, value) in headers) command("change-list", "http-header-fields", "append", "$name: $value")
        set("start", if (startMs > 0) (startMs / 1000.0).toString() else "none")
        set("pause", "no")
        command("loadfile", url)
    }

    fun setPaused(paused: Boolean) = set("pause", if (paused) "yes" else "no")
    fun seekTo(ms: Long) = command("seek", (ms / 1000.0).toString(), "absolute")
    fun setVolume(percent: Int) = set("volume", percent.coerceIn(0, 100).toString())
    fun setMuted(muted: Boolean) = set("mute", if (muted) "yes" else "no")
    fun setSpeed(speed: Float) = set("speed", speed.toString())
    fun selectAudio(id: Int) = set("aid", id.toString())
    fun selectSubtitle(id: Int) = set("sid", if (id < 0) "no" else id.toString())
    fun addSubtitle(url: String, title: String, language: String, select: Boolean) = command("sub-add", url, if (select) "select" else "auto", title, language)
    fun setSubtitleScale(scale: Float) = set("sub-scale", scale.toString())

    override fun close() {
        synchronized(this) {
            if (!closed.compareAndSet(false, true)) return
            lib.mpv_wakeup(mpv)
        }
    }

    // ---- its own thread ----------------------------------------------------------------------

    private fun watch() {
        var started = false
        var failed = false
        var window = 0L
        while (!closed.get()) {
            // Until something happens, at most a fifth of a second: the position moves by itself.
            var wait = if (window == 0L) 0.02 else 0.2
            while (true) {
                val event = lib.mpv_wait_event(mpv, wait)
                wait = 0.0
                when (event.getInt(0)) {
                    LibMpv.EVENT_NONE -> break
                    LibMpv.EVENT_SHUTDOWN -> return
                    LibMpv.EVENT_FILE_LOADED -> failed = false
                    LibMpv.EVENT_PLAYBACK_RESTART -> started = true
                    LibMpv.EVENT_END_FILE -> {
                        val end = event.getPointer(16)
                        if (end.getInt(0) == LibMpv.END_ERROR) failed = true
                        started = false
                    }
                }
            }
            if (closed.get()) break
            text("window-id")?.toLongOrNull()?.takeIf { it != window }?.let { window = it; onWindow(it) }
            now.value = read(started, failed)
        }
        // (Can take seconds with a server that does not answer: the window is not held up by it.)
        lib.mpv_terminate_destroy(mpv)
    }

    private fun read(started: Boolean, failed: Boolean) = MpvState(
        started = started,
        waiting = !started || flag("paused-for-cache") || flag("seeking"),
        paused = flag("pause"),
        positionMs = ms("time-pos"),
        durationMs = ms("duration"),
        loadedMs = ms("demuxer-cache-time"),
        ended = started && flag("eof-reached"),
        failed = failed,
        volume = text("volume")?.toDoubleOrNull()?.toInt() ?: 100,
        muted = flag("mute"),
        tracks = tracks(),
    )

    private fun tracks(): List<MpvTrack> = List(text("track-list/count")?.toIntOrNull() ?: 0) { i ->
        fun of(what: String) = text("track-list/$i/$what")
        MpvTrack(of("id")?.toIntOrNull() ?: -1, of("type").orEmpty(), of("title"), of("lang"), of("selected") == "yes")
    }.filter { it.id >= 0 && (it.kind == "audio" || it.kind == "sub") }

    private fun text(name: String): String? {
        val p = lib.mpv_get_property_string(mpv, name) ?: return null
        return try {
            p.getString(0, "UTF-8")
        } finally {
            lib.mpv_free(p)
        }
    }

    private fun flag(name: String) = text(name) == "yes"
    private fun ms(name: String) = ((text(name)?.toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0)
}
