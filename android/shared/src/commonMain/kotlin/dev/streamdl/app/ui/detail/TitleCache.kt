package dev.streamdl.app.ui.detail

import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.ui.tv.stillOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * What the app knows of a title before its addons are asked: the poster that was tapped (name,
 * picture, year), or the details loaded a while ago. A title's page opens with that and fills in
 * the rest. In memory only; main thread only.
 */
object TitleCache {
    private const val MAX_HINTS = 40
    /** (With a remote every title it rests on counts, not only those that are opened.) */
    private const val MAX_DETAILS = 40

    /** New episodes and changed pages come through on every visit anyway; this only limits what is shown for a moment. */
    private const val DETAILS_MS = 60 * 60_000L

    private class Loaded(val meta: MetaDetail, val at: Long)

    /** Oldest first. */
    private val hints = LinkedHashMap<String, MetaDetail>()
    private val details = LinkedHashMap<String, Loaded>()

    private fun key(kind: String, id: String) = "$kind|$id"

    /** A poster was tapped. */
    fun tapped(item: MetaPreview) = hint(
        MetaDetail(
            id = item.id, kind = item.kind, name = item.name, poster = item.poster, background = item.background, logo = item.logo,
            description = item.description, releaseInfo = item.releaseInfo, year = item.year, runtime = null,
            imdbRating = item.imdbRating, genres = item.genres, cast = emptyList(), directors = emptyList(),
            videos = emptyList(), defaultVideoId = null, inLibrary = false, watched = false,
            resumeVideoId = null, resumePositionMs = 0,
        ),
    )

    /** A poster of the library or of Continue watching was tapped. */
    fun tapped(item: LibraryItem) = hint(
        MetaDetail(
            id = item.id, kind = item.kind, name = item.name, poster = item.poster, background = stillOf(item.id, item.kind), logo = null,
            description = null, releaseInfo = null, year = null, runtime = null,
            imdbRating = null, genres = emptyList(), cast = emptyList(), directors = emptyList(),
            videos = emptyList(), defaultVideoId = null, inLibrary = false, watched = false,
            resumeVideoId = null, resumePositionMs = 0,
        ),
    )

    /** A download was clicked: what is known of its title without asking. */
    fun tapped(kind: String, id: String, name: String, poster: String?, year: Int? = null, description: String? = null) = hint(
        MetaDetail(
            id = id, kind = kind, name = name, poster = poster, background = null, logo = null,
            description = description, releaseInfo = year?.toString(), year = year, runtime = null,
            imdbRating = null, genres = emptyList(), cast = emptyList(), directors = emptyList(),
            videos = emptyList(), defaultVideoId = null, inLibrary = false, watched = false,
            resumeVideoId = null, resumePositionMs = 0,
        ),
    )

    private fun hint(meta: MetaDetail) {
        val key = key(meta.kind, meta.id)
        hints.remove(key)
        hints[key] = meta
        while (hints.size > MAX_HINTS) hints.remove(hints.keys.first())
    }

    /** What the tapped poster said of the title: enough for the top of its page, nothing to play. */
    fun hint(kind: String, id: String): MetaDetail? = hints[key(kind, id)]

    /** The title's details were loaded. */
    fun loaded(kind: String, id: String, meta: MetaDetail) {
        val key = key(kind, id)
        details.remove(key)
        details[key] = Loaded(meta, monotonicMillis())
        while (details.size > MAX_DETAILS) details.remove(details.keys.first())
    }

    /** The title may be opened in a moment: its details are asked for now. */
    suspend fun expect(kind: String, id: String) {
        if (details(kind, id) != null || !Platform.current.isOnline()) return
        try {
            loaded(kind, id, CoreProvider.await().meta(kind, id))
        } catch (t: Throwable) {
            // Its page says so, if it is opened.
            if (t is CancellationException) throw t
        }
    }

    private val scope by lazy { MainScope() }
    private var asking: Job? = null

    /**
     * The remote rests on this title: its details are asked for, without it counting as opened. One at a time: the next one
     * ends this one. (Opened meanwhile, its page waits for the same answer.)
     */
    fun askSoon(kind: String, id: String) {
        asking?.cancel()
        if (details(kind, id) != null || !Platform.current.isOnline()) return
        asking = scope.launch {
            try {
                val meta = CoreProvider.await().lookAhead(kind, id)
                // (Its page may have been quicker, and know more by now.)
                if (details(kind, id) == null) loaded(kind, id, meta)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    /** The details as they were loaded last, if that was not long ago. */
    fun details(kind: String, id: String): MetaDetail? =
        details[key(kind, id)]?.takeIf { monotonicMillis() - it.at < DETAILS_MS }?.meta

    /** Another account or profile is open: "watched" and "in library" were of the one before. */
    fun clear() {
        asking?.cancel()
        hints.clear()
        details.clear()
    }
}
