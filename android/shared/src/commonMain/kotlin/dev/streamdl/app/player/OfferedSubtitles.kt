package dev.streamdl.app.player

/**
 * The subtitle files of a video for a player that makes a track of each file it loads (VLC). A file is loaded when it is
 * chosen, not before: there may be hundreds, and such a track has no name that says what it is. The files have ids of their
 * own here, above all of the player's. Main thread only.
 */
internal class OfferedSubtitles(private val player: Tracks) {
    interface Tracks {
        /** The ids of the subtitle tracks it has now. */
        fun ids(): List<Int>
        fun current(): Int
        fun select(id: Int)

        /** Loads [file] and shows it; its track comes a moment later. */
        fun load(file: SubtitleFile)

        /** The language of the subtitles it shows by itself. Null: none, or not known. */
        fun shownLanguage(): String?

        /** The video is open, and its own tracks are known. */
        fun isOpen(): Boolean
    }

    private class Offered(val id: Int, val file: SubtitleFile) {
        var track: Int? = null
        var dead = false
    }

    private val offered = ArrayList<Offered>()

    /** To be shown once the video is open. */
    private var wanted: Offered? = null

    /** Is being loaded, and the tracks that were there before. */
    private var loading: Offered? = null
    private var before: Set<Int> = emptySet()
    private var patience = 0

    /** Nobody chose what is being loaded: if it is not to be had, the next one in its language takes its place. */
    private var byItself = false

    /** That one is still to be offered. */
    private var missing: String? = null

    val files: List<Pair<Int, SubtitleFile>> get() = offered.map { it.id to it.file }

    fun forget() {
        offered.clear()
        wanted = null
        loading = null
        missing = null
    }

    fun add(file: SubtitleFile, select: Boolean) {
        val new = Offered(FIRST_ID + offered.size, file)
        offered += new
        if (select || wanted == null && missing == languageCode(file.lang)) wanted = new
    }

    /** The tracks of the video itself. */
    fun inside(): List<Int> {
        val mine = offered.mapNotNull { it.track }
        return player.ids().filter { it !in mine && (loading == null || it in before) }
    }

    fun current(): Int {
        (wanted ?: loading)?.let { return it.id }
        val now = player.current()
        return offered.firstOrNull { it.track == now }?.id ?: now
    }

    fun select(id: Int) {
        wanted = null
        loading = null
        missing = null
        byItself = false
        val file = offered.firstOrNull { it.id == id } ?: return player.select(id)
        val track = file.track?.takeIf { it in player.ids() }
        if (track != null) return player.select(track)
        if (!player.isOpen()) {
            wanted = file
            return
        }
        before = player.ids().toSet()
        loading = file
        patience = PATIENCE
        player.load(file.file)
    }

    /** Called a few times a second. */
    fun look() {
        wanted?.takeIf { player.isOpen() }?.let { file ->
            wanted = null
            // The video has them itself: those fit it best.
            if (player.shownLanguage() != languageCode(file.file.lang)) {
                // (Nobody asked for the one that the video shows meanwhile.)
                if (player.current() >= 0) player.select(-1)
                select(file.id)
                byItself = true
            }
            return
        }
        val file = loading ?: return
        val new = player.ids().filter { it !in before }
        if (new.isEmpty()) {
            // Nothing came of it: what is shown is what was shown.
            if (--patience <= 0) {
                loading = null
                file.dead = true
                if (byItself) languageCode(file.file.lang).let { language ->
                    wanted = offered.firstOrNull { !it.dead && languageCode(it.file.lang) == language }
                    if (wanted == null) missing = language
                }
            }
            return
        }
        val track = player.current().takeIf { it in new } ?: new.last()
        file.track = track
        loading = null
        if (player.current() != track) player.select(track)
    }

    private companion object {
        const val FIRST_ID = 100_000

        /** Looks, 4 a second: a slow server has 15 s. */
        const val PATIENCE = 60
    }
}
