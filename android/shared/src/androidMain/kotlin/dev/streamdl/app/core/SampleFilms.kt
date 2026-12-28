package dev.streamdl.app.core

import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaLink
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.StreamGroup
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.Video
import java.io.File

/**
 * Other sample data for [FakeCore]: a folder with `sample.tsv` and, for every film, the pictures
 * `<id>-poster`, `<id>-background` and `<id>-logo`. For looking at the pages with real art in them.
 */
class SampleFilms private constructor(private val folder: File) {

    companion object {
        fun of(folder: String?): SampleFilms? = folder?.let { SampleFilms(File(it)) }
        private const val ADDON = "https://%s.example/manifest.json"
    }

    private val lines = File(folder, "sample.tsv").readLines().map { it.split('\t') }.groupBy({ it[0] }, { it.drop(1) })
    private fun of(kind: String) = lines[kind].orEmpty()
    private fun list(text: String) = text.split(',').filter { it.isNotEmpty() }
    private fun picture(id: String, what: String) = File(folder, "$id-$what").path

    private val films = (of("movie").map { "movie" to it } + of("series").map { "series" to it }).associateBy { it.second[0] }

    val saved = listOf("tt1727587", "tt0056923", "tt0017136", "tt0021749", "tt0013442")
    val seen = of("seen").map { it[0] }
    val positions = of("at").associate { (id, part) -> id to minutes(id).let { (it * 600L * part.toInt()) to it * 60_000L } }

    private fun minutes(videoId: String) = films.getValue(videoId.substringBefore(':')).second[3].toLong()

    fun names(kind: String) = of(kind).map { Triple(it[0], it[1], it[2].toInt()) }
    fun runtime(id: String) = films[id]?.second?.get(3)?.let { "$it min" }

    fun preview(id: String): MetaPreview? = films[id]?.let { (kind, it) ->
        MetaPreview(
            id = id, kind = kind, name = it[1], poster = picture(id, "poster"), posterShape = PosterShape.POSTER,
            background = picture(id, "background"), logo = picture(id, "logo").takeIf { kind == "movie" }, description = it[6],
            releaseInfo = it[2], year = it[2].toInt(), imdbRating = it[5], genres = list(it[4]),
        )
    }

    fun cast(id: String) = films[id]?.second?.let { list(it[7]) }
    fun directors(id: String) = films[id]?.second?.let { list(it[8]) }

    fun links(id: String): List<MetaLink>? = films[id]?.second?.let {
        list(it[4]).map { name -> MetaLink("genres", name, "stremio:///discover") } +
            list(it[7]).map { name -> MetaLink("cast", name, "stremio:///search?search=$name") } +
            list(it[8]).map { name -> MetaLink("directors", name, "stremio:///search?search=$name") }
    }

    fun episodes(show: String): List<Video> = (1..3).flatMap { season ->
        of("episode").mapIndexed { i, (id, name, text) ->
            Video(
                id = "$show:$season:${i + 1}", title = name, season = season, episode = i + 1, released = "20${10 + season}-09-2${i}T00:00:00Z",
                overview = text, thumbnail = picture(id, "background"), watched = false, progress = 0f,
            )
        }
    }

    fun streams(request: Long, kind: String, metaId: String, videoId: String): List<CoreEvent> {
        val film = films[metaId]?.second
        val episode = videoId.split(':').drop(1).takeIf { it.size == 2 }?.let { ".S%02dE%02d".format(it[0].toInt(), it[1].toInt()) }
        val name = film?.get(1).orEmpty().replace(' ', '.') + (episode ?: ".${film?.get(2)}")
        val groups = of("stream").groupBy { it[0] }
        return listOf(CoreEvent.StreamsStarted(request, groups.keys.toList(), groups.keys.map { ADDON.format(it.hashCode()) })) +
            groups.map { (addon, rows) ->
                CoreEvent.StreamsLoaded(
                    request,
                    StreamGroup(
                        addon, ADDON.format(addon.hashCode()),
                        rows.mapIndexed { i, row ->
                            val (_, quality, file, languages, people, size) = row
                            // "[AB+]": it is ready.
                            val mark = row.getOrNull(6)?.let { "$it " }.orEmpty()
                            StreamItem(
                                id = "$request:$addon:$i", name = "$mark$addon\n$quality", description = "$name.$file\n👤 $people 💾 $size GB\n$languages",
                                source = StreamSource.Torrent("%040x".format("$addon$i$videoId".hashCode()), i, emptyList()),
                                filename = "$name.$file", sizeBytes = (size.toDouble() * 1e9).toLong(), headers = emptyMap(), bingeGroup = "$addon-$i",
                                addonUrl = ADDON.format(addon.hashCode()), addonName = addon, kind = kind, metaId = metaId, videoId = videoId,
                                playable = true, downloadable = true,
                            )
                        },
                        null,
                    ),
                )
            } + CoreEvent.StreamsFinished(request)
    }

    val loading = of("load").map { (id, state, part, size) -> download(id, DownloadState.valueOf(state), part.toInt(), size) }
    val finished = of("have").map { (id, size) -> download(id, DownloadState.COMPLETED, 100, size) }

    private fun download(videoId: String, state: DownloadState, percent: Int, size: String): Pair<DownloadItem, MetaSnapshot> {
        val film = preview(videoId.substringBefore(':'))!!
        val episode = episodes(film.id).firstOrNull { it.id == videoId }
        val bytes = (size.toDouble() * 1e9).toLong()
        val running = state == DownloadState.DOWNLOADING
        val item = DownloadItem(
            id = "dl-$videoId", metaId = film.id, kind = film.kind, videoId = videoId, title = film.name,
            subtitle = episode?.let { "S%02dE%02d - %s".format(it.season, it.episode, it.title) } ?: "${film.year}", poster = film.poster, state = state,
            downloadedBytes = bytes * percent / 100, totalBytes = bytes, progress = percent / 100f, speedBps = if (running) 18_200_000 else 0,
            etaSecs = if (running) bytes * (100 - percent) / 100 / 18_200_000 else null,
            error = if (state == DownloadState.FAILED) "The stream is no longer there" else null, streamKey = "sample",
        )
        return item to MetaSnapshot(
            metaId = film.id, kind = film.kind, name = film.name, year = film.year, poster = film.poster, background = film.background,
            description = film.description, videoId = videoId, season = episode?.season, episode = episode?.episode, episodeTitle = episode?.title,
            episodeOverview = episode?.overview, episodeThumbnail = episode?.thumbnail,
        )
    }

    private operator fun <T> List<T>.component6() = this[5]
}
