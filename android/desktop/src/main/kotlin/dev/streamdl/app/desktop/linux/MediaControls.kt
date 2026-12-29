package dev.streamdl.app.desktop.linux

import java.util.concurrent.Executors
import kotlin.math.abs

/** What the desktop shows of the player, and what its media keys can do. */
internal data class NowShown(val title: String, val subtitle: String, val playing: Boolean, val durationMs: Long, val canSeek: Boolean, val hasNext: Boolean)

/** What a media key, or a button of the desktop, asks for. Called on any thread. */
internal interface MediaKeys {
    fun play()
    fun pause()
    fun next()
    fun seekBy(ms: Long)
    fun stop()
    fun raise()
}

/**
 * The player as the desktop knows it (specifications.freedesktop.org/mpris-spec): the media keys, the ones of a headset, and the
 * controls in the panel and on the locked screen. The address of what plays is never told: every program can read this.
 */
internal class MediaControls(private val keys: MediaKeys, private val connect: () -> DBus?) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "media-keys").apply { isDaemon = true } }
    private var bus: DBus? = null
    private var shown: NowShown? = null
    private var name = NAME

    @Volatile
    private var position = 0L
    private var positionAt = 0L

    /** As often as wished: only what changed is told. Nothing any more after [close]. Window's thread. */
    fun show(now: NowShown, positionMs: Long) {
        if (worker.isShutdown) return
        val time = System.nanoTime() / 1_000_000
        val expected = position + if (shown?.playing == true) time - positionAt else 0
        val jumped = shown != null && abs(positionMs - expected) > JUMP_MS
        position = positionMs
        positionAt = time
        if (now == shown && !jumped) return
        val before = shown
        shown = now
        worker.execute {
            runCatching {
                val bus = bus ?: begin(now) ?: return@runCatching
                if (now != before) bus.tell(PATH, "org.freedesktop.DBus.Properties", "PropertiesChanged", "sa{sv}as", PLAYER, player(now), emptyList<String>())
                if (jumped) bus.tell(PATH, PLAYER, "Seeked", "x", positionMs * 1000)
            }
        }
    }

    private fun begin(now: NowShown): DBus? {
        val bus = connect() ?: return null
        latest = now
        bus.offer(PATH) { face, method, words -> answer(face, method, words) }
        if (!bus.takeName(name)) {
            name = "$NAME.instance${ProcessHandle.current().pid()}"
            bus.takeName(name)
        }
        this.bus = bus
        return bus
    }

    @Volatile
    private var latest: NowShown? = null

    private fun player(now: NowShown): Map<String, Variant> {
        latest = now
        val about = buildMap {
            put("mpris:trackid", Variant("o", "$PATH/now"))
            put("xesam:title", Variant("s", now.title))
            if (now.subtitle.isNotBlank()) put("xesam:artist", Variant("as", listOf(now.subtitle)))
            if (now.durationMs > 0) put("mpris:length", Variant("x", now.durationMs * 1000))
        }
        return mapOf(
            "PlaybackStatus" to Variant("s", if (now.playing) "Playing" else "Paused"),
            "Metadata" to Variant("a{sv}", about),
            "CanGoNext" to Variant("b", now.hasNext),
            "CanSeek" to Variant("b", now.canSeek),
            "CanGoPrevious" to Variant("b", false),
            "CanPlay" to Variant("b", true),
            "CanPause" to Variant("b", true),
            "CanControl" to Variant("b", true),
            "Rate" to Variant("d", 1.0),
            "MinimumRate" to Variant("d", 1.0),
            "MaximumRate" to Variant("d", 1.0),
        )
    }

    private fun of(face: String): Map<String, Variant> = when (face) {
        APP -> mapOf(
            "Identity" to Variant("s", "StreamDL"),
            "DesktopEntry" to Variant("s", "streamdl"),
            "CanRaise" to Variant("b", true),
            "CanQuit" to Variant("b", false),
            "HasTrackList" to Variant("b", false),
            "SupportedUriSchemes" to Variant("as", emptyList<String>()),
            "SupportedMimeTypes" to Variant("as", emptyList<String>()),
        )
        PLAYER -> latest?.let(::player).orEmpty() + ("Position" to Variant("x", position * 1000))
        else -> emptyMap()
    }

    private fun answer(face: String, method: String, words: List<Any>): Pair<String, List<Any>>? {
        when ("$face.$method") {
            "org.freedesktop.DBus.Properties.Get" -> return of(words[0] as String)[words[1]]?.let { "v" to listOf(it) }
            "org.freedesktop.DBus.Properties.GetAll" -> return "a{sv}" to listOf(of(words[0] as String))
            "org.freedesktop.DBus.Properties.Set" -> {}
            "org.freedesktop.DBus.Peer.Ping" -> {}
            "$APP.Raise" -> keys.raise()
            "$APP.Quit" -> {}
            "$PLAYER.Play" -> keys.play()
            "$PLAYER.Pause" -> keys.pause()
            "$PLAYER.PlayPause" -> if (latest?.playing == true) keys.pause() else keys.play()
            "$PLAYER.Stop" -> keys.stop()
            "$PLAYER.Next" -> if (latest?.hasNext == true) keys.next()
            "$PLAYER.Previous" -> {}
            "$PLAYER.Seek" -> keys.seekBy(words[0] as Long / 1000)
            "$PLAYER.SetPosition" -> keys.seekBy(words[1] as Long / 1000 - position)
            else -> return null
        }
        return "" to emptyList()
    }

    override fun close() {
        worker.execute {
            runCatching {
                bus?.withdraw(PATH)
                bus?.leaveName(name)
            }
            bus = null
        }
        worker.shutdown()
    }

    private companion object {
        const val NAME = "org.mpris.MediaPlayer2.streamdl"
        const val PATH = "/org/mpris/MediaPlayer2"
        const val APP = "org.mpris.MediaPlayer2"
        const val PLAYER = "org.mpris.MediaPlayer2.Player"
        const val JUMP_MS = 2_000L
    }
}
