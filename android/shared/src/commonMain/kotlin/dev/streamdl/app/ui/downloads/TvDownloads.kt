package dev.streamdl.app.ui.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.OfflineEpisode
import dev.streamdl.app.bridge.OfflineMovie
import dev.streamdl.app.bridge.OfflineShow
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.FromTop
import dev.streamdl.app.ui.common.RemoteStays
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.formatBytes
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.formatSpeed
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.streams.asSentence
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.posterFor
import dev.streamdl.app.ui.tv.ClockText
import dev.streamdl.app.ui.tv.FilmRow
import dev.streamdl.app.ui.tv.MenuFoot
import dev.streamdl.app.ui.tv.RowsFrom
import dev.streamdl.app.ui.tv.RowsHeading
import dev.streamdl.app.ui.tv.RowsWide
import dev.streamdl.app.ui.tv.TopFade
import dev.streamdl.app.ui.tv.TvSide
import dev.streamdl.app.ui.tv.stillOf
import kotlin.coroutines.resume

/** What is on its way and what is here, at the right; how full the device is, at the left. */
@Composable
internal fun TvDownloads(
    app: AppViewModel, downloads: List<DownloadItem>, shows: List<OfflineShow>, movies: List<OfflineMovie>, stats: StorageStats?, folder: DownloadFolder.Now?,
    onOpenShow: (String) -> Unit, onOpenTitle: (kind: String, metaId: String) -> Unit, onOtherStream: (DownloadItem) -> Unit, onCancel: (DownloadItem) -> Unit, onCancelAll: (Line.Waiting) -> Unit, onDeleteShow: (OfflineShow) -> Unit, onDeleteMovie: (OfflineMovie) -> Unit,
    fileActions: (delete: () -> Unit, request: () -> PlayRequest) -> List<RowAction>,
) {
    val remote = rememberRemotePlace()
    val list = rememberLazyListState()
    val lines = remember(downloads) { loadingLines(downloads) }
    val first = lines.firstOrNull()?.let { "q:${it.id}" } ?: shows.firstOrNull()?.let { "show:${it.metaId}" } ?: movies.firstOrNull()?.let { "movie:${it.downloadId}" }
    RemoteStays(remote, remember(lines, shows, movies) { lines.map { "q:${it.id}" } + shows.map { "show:${it.metaId}" } + movies.map { "movie:${it.downloadId}" } })
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = TvSide, top = 79.dp).width(204.dp)) {
            Text("Downloads", style = MaterialTheme.typography.displayMedium, maxLines = 1, softWrap = false)
            if (stats != null) Storage(stats)
            Column(Modifier.padding(top = 26.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (downloads.isNotEmpty()) {
                    val running = downloads.any { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED || it.state == DownloadState.PREPARING }
                    val failed = !running && downloads.all { it.state == DownloadState.FAILED }
                    Button({ if (running) app.pauseAll() else app.resumeAll() }) {
                        Icon(if (running) House.pause else if (failed) House.retry else House.play, null, Modifier.padding(end = 10.dp).size(20.dp))
                        Text(if (running) "Pause all" else if (failed) "Retry all" else "Resume all", maxLines = 1)
                    }
                }
                if (stats != null && (stats.moving || stats.elsewhere > 0)) {
                    Text(if (stats.moving) "Moving ${videos(stats.elsewhere)}" else "${videos(stats.elsewhere)} in another folder", style = MaterialTheme.typography.bodySmall, color = Stage.Mid)
                    Button({ if (stats.moving) app.stopMoving() else app.moveLibrary() }) { Text(if (stats.moving) "Stop moving" else "Move them here", maxLines = 1) }
                }
                if (folder?.hasOlder == true) Button({ app.changeFolder { it.pick(older = true) } }) { Text("Add older ones", maxLines = 1) }
                if (folder?.canOpen == true) Button({ app.changeFolder { it.open() } }) { Text("Open folder", maxLines = 1) }
            }
        }
        FromTop(46.dp) {
            LazyColumn(
                Modifier.padding(start = RowsFrom, top = MenuFoot).width(RowsWide).fillMaxHeight().focusRestorer(), list, contentPadding = PaddingValues(top = 12.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (downloads.isNotEmpty()) item(key = "downloading") { RowsHeading("Downloading", first = true) }
                items(lines, key = { "q:${it.id}" }, contentType = { "film" }) { line ->
                    val place = Modifier.remotePlace(remote, "q:${line.id}", first = first == "q:${line.id}")
                    if (line is Line.Waiting) WaitingRow(app, line, place, onOpenTitle, onCancelAll) else downloads.firstOrNull { it.id == line.id }?.let { LoadingRow(app, it, place, onOpenTitle, onOtherStream, onCancel) }
                }
                if (shows.isNotEmpty() || movies.isNotEmpty()) item(key = "downloaded") { RowsHeading("Downloaded", first = downloads.isEmpty()) }
                items(shows, key = { "show:${it.metaId}" }, contentType = { "film" }) { show ->
                    FilmRow(
                        stillOf(show.metaId, show.kind), show.posterPath, show.name, "${episodes(show.episodeCount)}, ${formatBytes(show.sizeBytes)}", null, null, House.right, "Show the episodes",
                        Modifier.remotePlace(remote, "show:${show.metaId}", first = first == "show:${show.metaId}"),
                        rememberRowMenu(listOf(RowAction("Open details", icon = House.info) { onOpenTitle(show.kind, show.metaId) }, RowAction("Delete", danger = true, icon = House.trash) { onDeleteShow(show) }), show.name),
                    ) { onOpenShow(show.metaId) }
                }
                items(movies, key = { "movie:${it.downloadId}" }, contentType = { "film" }) { movie ->
                    FilmRow(
                        stillOf(movie.metaId, movie.kind), movie.posterPath, movie.name, listOfNotNull(movie.year?.toString(), formatBytes(movie.sizeBytes), if (movie.watched) "Watched" else null).joinToString(", "), null,
                        progress = if (movie.durationMs > 0 && movie.positionMs > 0 && !movie.watched) movie.positionMs.toFloat() / movie.durationMs else null, House.play, "Play",
                        Modifier.remotePlace(remote, "movie:${movie.downloadId}", first = first == "movie:${movie.downloadId}"),
                        rememberRowMenu(listOf(RowAction("Open details", icon = House.info) { onOpenTitle(movie.kind, movie.metaId) }) + fileActions({ onDeleteMovie(movie) }) { movie.playRequest() }, movie.name),
                    ) { PlayerLauncher.play(movie.playRequest()) }
                }
            }
        }
        TopFade(list, RowsFrom - 30.dp, MenuFoot, RowsWide + 60.dp)
    }
}

@Composable
private fun LoadingRow(app: AppViewModel, item: DownloadItem, modifier: Modifier, onOpenTitle: (kind: String, metaId: String) -> Unit, onOtherStream: (DownloadItem) -> Unit, onCancel: (DownloadItem) -> Unit) {
    val failed = item.state == DownloadState.FAILED
    val menu = rememberRowMenu(
        listOf(
            RowAction("Open details", icon = House.info) { onOpenTitle(item.kind, item.metaId) },
            RowAction("Choose another version", icon = House.episodes) { onOtherStream(item) },
            RowAction(if (failed) "Remove" else "Cancel the download", danger = true, icon = House.close) { onCancel(item) },
        ),
        item.title, listOfNotNull(item.subtitle.takeIf { it.isNotBlank() }?.let(::spokenEpisode)),
    )
    FilmRow(
        stillOf(item.metaId, item.kind), item.poster, item.title, if (failed) "Failed. ${item.error?.let(::asSentence) ?: "Choose another version"}" else spokenEpisode(item.subtitle), stateOf(item).takeIf { !failed },
        progress = item.progress.takeIf { !failed || item.downloadedBytes > 0 },
        icon = when (item.state) {
            DownloadState.PAUSED -> House.play
            DownloadState.FAILED -> House.retry
            DownloadState.COMPLETED -> House.check
            else -> House.pause
        },
        does = when (item.state) {
            DownloadState.PAUSED -> "Resume"
            DownloadState.FAILED -> "Try again"
            else -> "Pause"
        },
        modifier, menu,
    ) { if (item.state != DownloadState.COMPLETED) app.pressDownload(item.id) }
}

/** Episodes of one season that wait for the same. */
@Composable
private fun WaitingRow(app: AppViewModel, line: Line.Waiting, modifier: Modifier, onOpenTitle: (kind: String, metaId: String) -> Unit, onCancelAll: (Line.Waiting) -> Unit) {
    val paused = line.first.state == DownloadState.PAUSED
    val which = line.which.removePrefix("${line.first.title}, ").replaceFirstChar(Char::uppercase)
    val menu = rememberRowMenu(
        listOf(
            RowAction("Open details", icon = House.info) { onOpenTitle(line.first.kind, line.first.metaId) },
            RowAction("Cancel the downloads", danger = true, icon = House.close) { onCancelAll(line) },
        ),
        line.first.title, listOf(which),
    )
    FilmRow(stillOf(line.first.metaId, line.first.kind), line.first.poster, line.first.title, which, waitingFor(line.first), null, if (paused) House.play else House.pause, if (paused) "Resume" else "Pause", modifier, menu) {
        line.items.forEach { if (paused) app.resume(it.id) else app.pause(it.id) }
    }
}

/** The episodes of one series that are on the device. */
@Composable
internal fun TvOfflineShow(
    show: OfflineShow, onOpen: () -> Unit, onDeleteAll: () -> Unit, onDelete: (OfflineEpisode) -> Unit, fileActions: (delete: () -> Unit, request: () -> PlayRequest) -> List<RowAction>,
) = Box(Modifier.fillMaxSize()) {
    val remote = rememberRemotePlace()
    val list = rememberLazyListState()
    val first = show.seasons.firstOrNull()?.episodes?.firstOrNull { !it.watched } ?: show.seasons.firstOrNull()?.episodes?.firstOrNull()
    RemoteStays(remote, remember(show) { show.seasons.flatMap { it.episodes }.map { "ep:${it.downloadId}" } })
    ClockText(Modifier.align(Alignment.TopEnd).padding(end = TvSide, top = 28.dp))
    Column(Modifier.padding(start = TvSide, top = 88.dp).width(230.dp)) {
        Text(show.name, style = posterFor(show.name, MaterialTheme.typography.headlineLarge), maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text("${episodes(show.episodeCount)}, ${formatBytes(show.sizeBytes)}", Modifier.padding(top = 8.dp, bottom = 24.dp), style = MaterialTheme.typography.labelMedium, color = Stage.Mid, maxLines = 1)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onOpen) { Text("All episodes", maxLines = 1) }
            Button(onDeleteAll) { Text("Delete all", maxLines = 1) }
        }
    }
    FromTop(46.dp) {
        LazyColumn(Modifier.padding(start = RowsFrom, top = MenuFoot).width(RowsWide).fillMaxHeight().focusRestorer(), list, contentPadding = PaddingValues(top = 12.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            show.seasons.forEachIndexed { i, season ->
                item(key = "season:${season.season}") { RowsHeading(if (season.season == 0) "Specials" else "Season ${season.season}", first = i == 0) }
                items(season.episodes, key = { "ep:${it.downloadId}" }, contentType = { "film" }) { episode ->
                    FilmRow(
                        episode.thumbnailPath, show.posterPath, "${episode.episode}. ${episode.title}", listOfNotNull(formatBytes(episode.sizeBytes), if (episode.watched) "Watched" else null).joinToString(", "), null,
                        progress = if (episode.durationMs > 0 && episode.positionMs > 0 && !episode.watched) episode.positionMs.toFloat() / episode.durationMs else null, House.play, "Play",
                        Modifier.remotePlace(remote, "ep:${episode.downloadId}", first = episode === first),
                        rememberRowMenu(fileActions({ onDelete(episode) }) { episode.playRequest(show) }, episode.title),
                    ) { PlayerLauncher.play(episode.playRequest(show)) }
                }
            }
        }
    }
    TopFade(list, RowsFrom - 30.dp, MenuFoot, RowsWide + 60.dp)
}

private fun episodes(n: Int) = if (n == 1) "1 episode" else "$n episodes"

/** "S01E03 - Lord Snow" as it is said everywhere else on the screen. */
private fun spokenEpisode(subtitle: String) = subtitle.replace(Regex("^S0*(\\d+)E0*(\\d+)( - )?"), "S$1 E$2  ").trim()

private fun stateOf(item: DownloadItem): String? {
    val total = item.totalBytes?.takeIf { it > 0 }
    return when (item.state) {
        DownloadState.DOWNLOADING -> listOfNotNull(formatSpeed(item.speedBps).takeIf { item.speedBps > 0 }, item.etaSecs?.let(::formatEta)).joinToString(", ").ifEmpty { "Starting" }
        DownloadState.PAUSED -> if (total != null && item.downloadedBytes > 0) "Paused, ${formatBytes(item.downloadedBytes)} of ${formatBytes(total)}" else "Paused"
        DownloadState.QUEUED -> item.error ?: "Queued"
        DownloadState.PREPARING -> item.error ?: "Preparing"
        DownloadState.COMPLETED -> "Finishing"
        DownloadState.FAILED -> null
    }
}

/** How full the device is, and with what. */
@Composable
private fun Storage(stats: StorageStats) {
    val total = stats.totalBytes
    val other = (total - stats.freeBytes - stats.downloadsBytes).coerceAtLeast(0)
    val free = Stage.Paper.copy(alpha = 0.18f)
    if (total > 0) Box(Modifier.padding(top = 25.dp).fillMaxWidth().height(6.dp).drawBehind {
        val round = CornerRadius(3.dp.toPx())
        val gap = 2.dp.toPx()
        var x = 0f
        fun part(share: Float, color: Color) {
            // A small download still shows.
            val wide = (size.width * share).coerceAtLeast(3.dp.toPx()).coerceAtMost(size.width - x)
            drawRoundRect(color, Offset(x, 0f), Size((wide - gap).coerceAtLeast(1f), size.height), round)
            x += wide
        }
        if (stats.downloadsBytes > 0) part(stats.downloadsBytes.toFloat() / total, Stage.Lamp)
        if (other > 0) part(other.toFloat() / total, Stage.Dim)
        if (size.width - x > 1f) drawRoundRect(free, Offset(x, 0f), Size(size.width - x, size.height), round)
    })
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Share(Stage.Lamp, "StreamDL", stats.downloadsBytes)
        if (total > 0) Share(Stage.Dim, "Other", other)
        Share(Stage.Paper.copy(alpha = 0.3f), "Free", stats.freeBytes)
    }
}

@Composable
private fun Share(color: Color, name: String, bytes: Long) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(10.dp).drawBehind { drawCircle(color) })
    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    Text(formatBytes(bytes), style = MaterialTheme.typography.labelMedium, color = Color(0xFFD8D0C5), maxLines = 1)
}
