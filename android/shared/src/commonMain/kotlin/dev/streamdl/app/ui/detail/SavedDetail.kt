package dev.streamdl.app.ui.detail

import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.Video

/**
 * A title's page from what was saved with its downloads (`offline_library`, no network): the
 * name, year, poster and description, and for a show its downloaded episodes. Used when the
 * addons cannot be asked (offline), so a downloaded title opens with a working Play button
 * instead of an error. Null when nothing of [metaId] is downloaded. In-library state and the
 * position to resume come from the library afterwards, as for any page.
 */
fun savedDetailOf(library: OfflineLibrary, metaId: String): MetaDetail? {
    library.movies.firstOrNull { it.metaId == metaId }?.let { m ->
        return MetaDetail(
            id = m.metaId, kind = m.kind, name = m.name,
            poster = m.posterPath, background = null, logo = null, description = m.description,
            releaseInfo = m.year?.toString(), year = m.year, runtime = null, imdbRating = null,
            genres = emptyList(), cast = emptyList(), directors = emptyList(),
            videos = emptyList(), defaultVideoId = m.videoId,
            inLibrary = false, watched = m.watched,
            resumeVideoId = null, resumePositionMs = 0,
        )
    }
    val show = library.shows.firstOrNull { it.metaId == metaId } ?: return null
    val videos = show.seasons
        .flatMap { it.episodes }
        .sortedWith(compareBy({ it.season == 0 }, { it.season }, { it.episode }))
        .map { e ->
            Video(
                id = e.videoId, title = e.title, season = e.season, episode = e.episode,
                released = null, overview = e.overview, thumbnail = e.thumbnailPath,
                watched = e.watched,
                progress = if (e.durationMs > 0 && !e.watched) (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) else 0f,
            )
        }
    return MetaDetail(
        id = show.metaId, kind = show.kind, name = show.name,
        poster = show.posterPath, background = null, logo = null, description = show.description,
        releaseInfo = show.year?.toString(), year = show.year, runtime = null, imdbRating = null,
        genres = emptyList(), cast = emptyList(), directors = emptyList(),
        videos = videos, defaultVideoId = null,
        inLibrary = false, watched = videos.isNotEmpty() && videos.all { it.watched },
        resumeVideoId = null, resumePositionMs = 0,
    )
}
