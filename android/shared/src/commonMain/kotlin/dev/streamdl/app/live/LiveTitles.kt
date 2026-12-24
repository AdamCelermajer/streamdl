package dev.streamdl.app.live

import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform

/** What a title turned out to be when it was played. */
data class SeenAs(val live: Boolean, val sound: Boolean)

/**
 * What the player found out about titles whose type does not say it: a radio station that its
 * addon calls a movie is a station from the second time on, with "Listen" and without
 * "Download". Title ids only, on this device only, the last [MAX] of them. Main thread.
 */
class LiveTitles(private val store: () -> KeyValueStore) {
    private var titles: LinkedHashMap<String, SeenAs>? = null

    fun of(metaId: String): SeenAs? = load()[metaId]

    fun isLive(metaId: String): Boolean = of(metaId)?.live == true

    /** The player has opened [metaId]. */
    fun saw(metaId: String, live: Boolean, sound: Boolean) {
        if (metaId.isBlank() || '\n' in metaId) return
        val known = load()
        val seen = SeenAs(live, sound).takeIf { live || sound }
        if (known[metaId] == seen) return
        known.remove(metaId)
        if (seen != null) known[metaId] = seen
        while (known.size > MAX) known.remove(known.keys.first())
        store().putString(KEY, known.entries.joinToString("\n") { (id, s) -> (if (s.live) "l" else "-") + (if (s.sound) "s" else "-") + id })
    }

    private fun load(): LinkedHashMap<String, SeenAs> = titles ?: LinkedHashMap<String, SeenAs>().also { map ->
        store().getString(KEY)?.lineSequence()?.filter { it.length > 2 }?.forEach { map[it.substring(2)] = SeenAs(it[0] == 'l', it[1] == 's') }
        titles = map
    }

    companion object {
        private const val KEY = "titles"
        const val MAX = 200

        val shared = LiveTitles { Platform.current.settings("live") }
    }
}
