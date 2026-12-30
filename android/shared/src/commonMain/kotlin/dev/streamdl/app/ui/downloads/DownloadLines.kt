package dev.streamdl.app.ui.downloads

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineLibrary
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineShow
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatSpeed

// The rules of the page of downloads on a computer: its lines, what they say, and what is selected. (A television has its lines, too.)

/** Something on the page that can be clicked and selected. */
internal sealed interface Line {
    /** What is selected goes by it: a download keeps it when it is finished. */
    val id: String

    /** Not finished: one download, or several that wait together. */
    sealed interface Loading : Line {
        val items: List<Running>
        val first: Running get() = items.first()
    }

    /** One that is not finished, without what changes twice a second (that is read where it is shown). [begun]: a part of it is here. */
    data class Running(
        override val id: String, val kind: String, val metaId: String, val videoId: String, val title: String, val subtitle: String, val poster: String?,
        val state: DownloadState, val note: String?, val begun: Boolean,
    ) : Loading {
        override val items get() = listOf(this)
        val episode: EpisodeName? = EpisodeName.of(subtitle)
    }

    /** Episodes of one season that wait for the same. */
    data class Waiting(override val items: List<Running>) : Loading {
        override val id get() = "wait:${first.metaId}:${first.episode?.season}:${first.state}:${first.note}"
    }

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

/** What "S01E03 - Its title" ([DownloadItem.subtitle]) says. */
internal data class EpisodeName(val season: Int, val number: Int, val title: String) {
    companion object {
        private val Form = Regex("""S(\d+)E(\d+)(?: - (.*))?""")
        fun of(text: String): EpisodeName? = Form.matchEntire(text)?.destructured?.let { (season, number, title) -> EpisodeName(season.toInt(), number.toInt(), title) }
    }
}

/** In the order of the queue; episodes that wait together are where the first of them is. */
internal fun loadingLines(items: List<DownloadItem>): List<Line.Loading> = items.map {
    // (While it downloads the core has nothing to say that is shown.)
    Line.Running(
        it.id, it.kind, it.metaId, it.videoId, it.title, it.subtitle, it.poster, it.state, it.error.takeIf { _ -> it.state != DownloadState.DOWNLOADING }, begun = it.downloadedBytes > 0,
    )
}.groupBy { if (it.waits && it.episode != null) listOf(it.metaId, it.episode.season, it.state, it.note) else it.id }.values.map { if (it.size == 1) it.first() else Line.Waiting(it) }

private val Line.Running.waits: Boolean get() = !begun && (state == DownloadState.QUEUED || state == DownloadState.PAUSED)

internal val Line.Running.active: Boolean get() = state == DownloadState.DOWNLOADING || state == DownloadState.QUEUED || state == DownloadState.PREPARING

/** The film's name, or that of the (first) episode. */
internal val Line.Loading.name: String get() = first.episode?.title?.takeIf { it.isNotBlank() } ?: first.title

/** "1927", or "The Show, episodes 5 and 6". */
internal val Line.Loading.which: String get() {
    val episode = first.episode ?: return first.subtitle
    return "${first.title}, ${episodesNamed(episode.season, items.mapNotNull { it.episode?.number })}"
}

/** "episode 4", "episodes 5 and 6", "season 2, episodes 1 to 3 and 7". */
internal fun episodesNamed(season: Int, numbers: List<Int>): String {
    val runs = ArrayList<IntRange>()
    for (n in numbers.distinct().sorted()) if (runs.lastOrNull()?.last == n - 1) runs[runs.lastIndex] = runs.last().first..n else runs += n..n
    val parts = runs.flatMap { if (it.last - it.first < 2) it.map(Int::toString) else listOf("${it.first} to ${it.last}") }
    val all = if (parts.size < 2) parts.joinToString() else parts.dropLast(1).joinToString() + " and " + parts.last()
    return listOfNotNull(if (season == 0) "specials" else if (season > 1) "season $season" else null, (if (numbers.size == 1) "episode " else "episodes ") + all).joinToString()
}

/** "3.4 of 4.8 GB, 18.2 MB/s". */
internal fun sizesText(item: DownloadItem): String {
    val whole = item.totalBytes?.takeIf { it > 0 }?.let(::formatBytes)
    val here = formatBytes(item.downloadedBytes)
    val unit = whole?.substringAfterLast(NBSP)
    val sizes = if (whole == null) here else "${if (here.endsWith("$NBSP$unit")) here.substringBeforeLast(NBSP) else here} of $whole"
    val waits = item.error?.takeIf { item.state == DownloadState.DOWNLOADING }
    return if (item.speedBps > 0) "$sizes, ${formatSpeed(item.speedBps)}" else if (waits != null) "$sizes, ${waits.replaceFirstChar(Char::lowercase)}" else sizes
}

private const val NBSP = '\u00A0'

/** Why it does not load now. */
internal fun waitingFor(line: Line.Running): String = if (line.state == DownloadState.QUEUED && line.note == null) "Waiting" else waitText(line.state, line.note)

internal val OfflineShow.episodes: List<OfflineEpisode> get() = seasons.flatMap { it.episodes }

internal fun episodesText(count: Int): String = if (count == 1) "1 episode" else "$count episodes"

/** Under a series: "2 episodes, 3 on the way". */
internal fun underSeries(show: OfflineShow, coming: Int): String =
    episodesText(show.episodeCount) + if (coming > 0) ", $coming on the way" else if (show.episodes.all { it.watched }) ", watched" else ""

/** What can be watched, the newest first. [open]: the series whose episodes are shown. */
internal fun readyLines(library: OfflineLibrary, open: String?): List<Line> {
    val titles = library.shows.map { show -> show.episodes.maxOfOrNull { it.completedAt }.let { it ?: 0 } to Line.Series(show, show.metaId == open) } +
        library.movies.map { it.completedAt to Line.Film(it) }
    return titles.sortedByDescending { it.first }.flatMap { (_, line) ->
        if (line is Line.Series && line.open) listOf(line) + line.show.episodes.map { Line.Episode(line.show, it) } else listOf(line)
    }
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
    val downloads: List<String> = lines.filterIsInstance<Line.Loading>().flatMap { line -> line.items.map { it.id } }

    /** Download id to size. */
    private val files: Map<String, Long> = lines.flatMap { line ->
        when (line) {
            is Line.Loading -> emptyList()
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
