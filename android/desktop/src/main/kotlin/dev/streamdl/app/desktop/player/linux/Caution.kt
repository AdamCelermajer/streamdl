package dev.streamdl.app.desktop.player.linux

import dev.streamdl.app.desktop.FileSettings
import dev.streamdl.app.desktop.Os
import dev.streamdl.app.platform.KeyValueStore

/**
 * A driver of the graphics card that falls over takes the app with it, and nothing can be done about it then. So it is noted
 * before a film begins that it does. If that note is still there at the next start, the film is shown in a more careful way, for
 * a week: first without the card's decoder, then without Vulkan, and at last without the card.
 */
internal class Caution(private val notes: KeyValueStore, private val today: () -> Long = { System.currentTimeMillis() / 86_400_000 }) {
    /** What the player does while it is noted. */
    enum class Doing { FILM, HDR }

    init {
        // (Read once: what is noted later is of this run.)
        Doing.entries.find { it.name == notes.getString(DOING) }?.let { doing ->
            if (doing == Doing.HDR) notes.putString(NO_HDR, today().toString()) else notes.putString(LEVEL, "${minOf(level + 1, WAYS.lastIndex)} ${today()}")
        }
        notes.putString(DOING, null)
    }

    private fun isRecent(day: String?) = day?.toLongOrNull()?.let { today() - it in 0 until DAYS } == true

    private val level: Int get() = notes.getString(LEVEL)?.split(' ')?.takeIf { it.size == 2 && isRecent(it[1]) }?.get(0)?.toIntOrNull()?.coerceIn(WAYS.indices) ?: 0

    /** Options for mpv. */
    val way: Map<String, String> get() = WAYS[level]

    /** The window for HDR can be tried. */
    val hdr: Boolean get() = level == 0 && !isRecent(notes.getString(NO_HDR))

    fun begins(what: Doing) = notes.putString(DOING, what.name)

    /** It went well for some seconds, or it ended as it should. */
    fun wentWell() = notes.putString(DOING, null)

    /** The window for HDR did not come: not again for a while. */
    fun withoutHdr() = notes.putString(NO_HDR, today().toString())

    companion object {
        /** Of this run. Null: not on this system. */
        val current: Caution? by lazy { if (Os.current == Os.LINUX) Caution(FileSettings.of("player")) else null }

        private const val DOING = "doing"
        private const val LEVEL = "careful"
        private const val NO_HDR = "no_hdr"
        private const val DAYS = 7

        /** (The last in the list draws without the card, when nothing else can.) */
        private val VULKAN = mapOf("vo" to "gpu-next,gpu,x11", "gpu-context" to "x11vk,x11egl")
        internal val WAYS = listOf(
            VULKAN,
            VULKAN + ("hwdec" to "no"),
            mapOf("vo" to "gpu,x11", "gpu-context" to "x11egl", "gpu-api" to "opengl", "hwdec" to "no"),
            mapOf("vo" to "x11", "hwdec" to "no"),
        )
    }
}
