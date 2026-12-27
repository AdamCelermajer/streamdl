package dev.streamdl.app.ui.downloads

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineShow

// The rules of the table of downloads: its lines, its columns, and what is selected in it.

/** A line of the table. */
internal sealed interface Line {
    /** What is selected goes by it: a download keeps it when it is finished. */
    val id: String

    /** One that is not finished, without what changes twice a second (that is read where it is shown). */
    data class Running(
        override val id: String, val kind: String, val metaId: String, val videoId: String, val title: String, val subtitle: String, val poster: String?,
        val state: DownloadState, val note: String?,
    ) : Line

    data class Film(val movie: OfflineMovie) : Line {
        override val id get() = movie.downloadId
    }

    /** [open]: its episodes are below it. */
    data class Series(val show: OfflineShow, val open: Boolean) : Line {
        override val id get() = "show:${show.metaId}"
    }

    data class Episode(val show: OfflineShow, val episode: OfflineEpisode) : Line {
        override val id get() = episode.downloadId
    }
}

internal fun runningLines(items: List<DownloadItem>): List<Line.Running> = items.map {
    // (While it downloads the core has nothing to say that is shown.)
    Line.Running(it.id, it.kind, it.metaId, it.videoId, it.title, it.subtitle, it.poster, it.state, it.error.takeIf { _ -> it.state != DownloadState.DOWNLOADING })
}

internal val Line.Running.active: Boolean get() = state == DownloadState.DOWNLOADING || state == DownloadState.QUEUED || state == DownloadState.PREPARING

internal val OfflineShow.episodes: List<OfflineEpisode> get() = seasons.flatMap { it.episodes }

/** What can be watched, the newest first. [open]: the series whose episodes are shown. */
internal fun readyLines(library: OfflineLibrary, open: Collection<String>): List<Line> {
    val titles = library.shows.map { show -> show.episodes.maxOfOrNull { it.completedAt }.let { it ?: 0 } to Line.Series(show, show.metaId in open) } +
        library.movies.map { it.completedAt to Line.Film(it) }
    return titles.sortedByDescending { it.first }.flatMap { (_, line) ->
        if (line is Line.Series && line.open) listOf(line) + line.show.episodes.map { Line.Episode(line.show, it) } else listOf(line)
    }
}

/** How wide the columns are; the title has the rest. 0: there is no room for it. */
internal data class Columns(val progress: Dp, val speed: Dp, val left: Dp, val size: Dp, val actions: Dp) {
    val besideTitle: Dp get() = progress + speed + left + size + actions
}

/** For a table [room] wide, with text [scale] times as large as usual: the speed goes first, then the time left; in a very narrow window all is below the title. */
internal fun columnsFor(room: Dp, scale: Float): Columns {
    val all = Columns(progress = room * 0.23f, speed = 100.dp * scale, left = 90.dp * scale, size = 90.dp * scale, actions = 96.dp)
    val least = 200.dp * scale
    return sequenceOf(all, all.copy(speed = 0.dp), all.copy(speed = 0.dp, left = 0.dp)).firstOrNull { room - it.besideTitle >= least }
        ?: Columns(0.dp, 0.dp, 0.dp, 0.dp, all.actions)
}

/** The lines that are selected, by [Line.id]. */
@Stable
internal class Selection {
    var ids by mutableStateOf(emptySet<String>())
        private set

    /** Where a row of lines starts that ends at a click with Shift. */
    private var from: String? = null

    /** Clicked without a key: nothing is selected any more. */
    fun start(id: String) {
        clear()
        from = id
    }

    fun toggle(id: String) {
        ids = if (id in ids) ids - id else ids + id
        from = id
    }

    /** All from the last click to [id]. */
    fun extend(id: String, lines: List<Line>) {
        val to = lines.indexOfFirst { it.id == id }
        val start = lines.indexOfFirst { it.id == from }.takeIf { it >= 0 } ?: to
        if (to < 0) return
        if (start == to) from = id
        ids = lines.subList(minOf(start, to), maxOf(start, to) + 1).mapTo(HashSet()) { it.id }
    }

    fun all(lines: List<Line>) {
        ids = lines.mapTo(HashSet()) { it.id }
    }

    fun clear() {
        if (ids.isNotEmpty()) ids = emptySet()
    }
}

/** What goes when several lines are removed. A series and one of its episodes can both be among them. */
internal class Removal(lines: List<Line>) {
    val downloads: List<String> = lines.filterIsInstance<Line.Running>().map { it.id }

    /** Download id to size. */
    private val files: Map<String, Long> = lines.flatMap { line ->
        when (line) {
            is Line.Running -> emptyList()
            is Line.Film -> listOf(line.movie.downloadId to line.movie.sizeBytes)
            is Line.Series -> line.show.episodes.map { it.downloadId to it.sizeBytes }
            is Line.Episode -> listOf(line.episode.downloadId to line.episode.sizeBytes)
        }
    }.toMap()
    val videos: List<String> get() = files.keys.toList()
    val bytes: Long get() = files.values.sum()

    /** "Delete 3 videos and cancel 1 download". */
    val label: String = listOfNotNull(
        if (files.isEmpty()) null else "Delete ${videos(files.size)}",
        if (downloads.isEmpty()) null else "${if (files.isEmpty()) "Cancel" else "cancel"} ${downloads.size} ${if (downloads.size == 1) "download" else "downloads"}",
    ).joinToString(" and ")
}
