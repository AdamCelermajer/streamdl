package dev.streamdl.app.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.live.onNow
import dev.streamdl.app.player.PlayerLauncher
import dev.streamdl.app.player.releasedAt
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.rememberDownloads
import dev.streamdl.app.ui.desk.Credit
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskMenu
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.desk.Prose
import dev.streamdl.app.ui.desk.SquareButton
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.WordGap
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.desk.reaches
import dev.streamdl.app.ui.episodes.DeviceOffset
import dev.streamdl.app.ui.episodes.longDate
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.offlineKey
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.AskFirst
import dev.streamdl.app.ui.streams.StreamsViewModel
import dev.streamdl.app.ui.streams.arrowState
import dev.streamdl.app.ui.streams.whole
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// The left side of a title's page on a computer: what it is about and what can be done with all of it. When an
// episode is chosen in the list, it is about that one.

@Composable
internal fun About(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, video: Video?, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val online by app.online.collectAsStateWithLifecycle()
    val wide = wideTitle()
    Column(modifier.verticalScroll(rememberScrollState())) {
        val lettered = TitleName(meta, video, state.channel, wide)
        val facts = Modifier.padding(top = if (lettered) 26.dp else 20.dp).widthIn(max = if (wide) 640.dp else 560.dp)
        val text = if (video != null) video.overview else meta.description
        if (state.channel) {
            val onNow = remember(meta) { meta.onNow(Clock.System.now()) }
            if (onNow != null) Column(facts) {
                Text("On now: ${onNow.title}", style = FactText, maxLines = 2, overflow = TextOverflow.Ellipsis)
                onNow.next?.let { Text("Next: $it", style = FactText, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        } else Facts(state, meta, video, facts)
        if (!text.isNullOrBlank()) {
            var all by rememberSaveable(text) { mutableStateOf(false) }
            var cut by remember(text) { mutableStateOf(false) }
            Text(
                text, style = AboutText, color = Prose, maxLines = if (all) Int.MAX_VALUE else if (wide) 5 else 3, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!all) cut = it.hasVisualOverflow },
                modifier = Modifier.padding(top = 12.dp).widthIn(max = if (wide) 560.dp else 500.dp).then(if (cut || all) Modifier.press(4.dp, label = if (all) "Less" else "All of it") { all = !all } else Modifier),
            )
        }
        // (Online: its addon does not answer, or no longer knows the title.)
        if (state.fromDevice) Text(if (online) "Could not load the details." else "You are offline.", style = DeskText.Body, color = Palette.TextDim, modifier = Modifier.padding(top = 12.dp))
        val top = if (wide) 32.dp else 24.dp
        // As high as the buttons that take its place.
        if (state.meta != null) Actions(app, vm, streams, meta, video, onOpenDownloads, Modifier.padding(top = top)) else Spacer(Modifier.height(top + 54.dp))
    }
}

/** A name of more letters than this is written smaller. */
private const val LONG_NAME = 32

/** The name as the title's own lettering, or in the letters of a poster. True: it is its own. */
@Composable
private fun TitleName(meta: MetaDetail, video: Video?, channel: Boolean, wide: Boolean): Boolean {
    val logo = meta.logo?.takeIf { it.isNotBlank() && !channel && video == null }
    var failed by remember(logo) { mutableStateOf(false) }
    if (logo != null && !failed) {
        AsyncImage(
            imageModel(logo), contentDescription = meta.name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, onError = { failed = true },
            modifier = Modifier.widthIn(max = if (wide) 560.dp else 460.dp).fillMaxWidth().height(if (wide) 210.dp else 150.dp),
        )
        return true
    }
    val picture = if (channel || Kinds.hasLogo(meta.kind)) (meta.poster ?: meta.logo)?.ifBlank { null } else null
    if (picture != null) TitlePicture(meta.kind, picture, meta.name, PosterShape.LANDSCAPE, Modifier.padding(bottom = 20.dp).size(208.dp, 117.dp).clip(RoundedCornerShape(6.dp)), showTitle = false)
    val name = if (video == null) meta.name else video.title.ifBlank { episodeName(video.episode, "") }
    val size = (if (wide) 1f else 0.85f) * (if (name.length > LONG_NAME) 0.65f else 1f)
    Text(
        name, style = NameText.copy(fontSize = NameText.fontSize * size, lineHeight = NameText.lineHeight * size), maxLines = 3, overflow = TextOverflow.Ellipsis,
        // (Lines closer than the letters are high: all that is taken away is taken above them.)
        modifier = Modifier.widthIn(max = if (wide) 640.dp else 560.dp).offset(y = 16.dp * size),
    )
    return false
}

private val FactText = DeskText.Body.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium).whole()
private val AboutText = DeskText.Prose.whole()
private val NameText = DeskText.Name.whole()

/** What is left of it, when it came, how long it is, genres and the rating, beside each other as far as there is room. */
@Composable
private fun Facts(state: DetailState, meta: MetaDetail, video: Video?, modifier: Modifier) {
    val series = state.isSeries
    val left = if (series && video == null) 0 else timeLeft(state, video?.id)
    val watched = left <= 0 && if (video != null) video.watched else !series && state.movieWatched && meta.resumePositionMs <= 0
    val facts = remember(meta.id, meta.releaseInfo, meta.runtime, meta.videos.size, video?.id, series) {
        if (video != null) listOfNotNull(lengthText(meta.runtime), releasedAt(video.released)?.let { longDate(it, DeviceOffset) })
        else listOfNotNull(yearsText(meta.releaseInfo) ?: meta.year?.toString(), if (series) meta.videos.count { it.season != 0 }.takeIf { it > 1 }?.let { "$it episodes" } else lengthText(meta.runtime))
    }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (left > 0) Text(formatEta(left / 1000), style = FactText, color = Palette.Lamp)
        else if (watched) Text("Watched", style = FactText, color = Palette.TextDim)
        facts.forEach { Text(it, style = FactText) }
        if (video == null) {
            Genres(meta.genres.take(3), remember(meta.links) { meta.linksOf("genres") })
            meta.imdbRating?.takeIf { it.isNotBlank() }?.let { Text("$it on IMDb", style = FactText) }
        }
    }
}

/** Those with an address in [links] can be clicked, and light up under the mouse. */
@Composable
private fun Genres(names: List<String>, links: Map<String, String>) {
    if (names.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Text(
        remember(names, links) {
            buildAnnotatedString {
                names.forEachIndexed { i, name ->
                    if (i > 0) append(", ")
                    val url = links[name]
                    val lit = SpanStyle(textDecoration = TextDecoration.Underline)
                    if (url == null) append(name) else withLink(LinkAnnotation.Clickable(name, TextLinkStyles(focusedStyle = lit, hoveredStyle = lit)) { uriHandler.openOutside(url) }) { append(name) }
                }
            }
        },
        style = FactText,
    )
}

/** Who made it, or of which series the episode is. [onSeries]: back to all of that. */
@Composable
internal fun rememberCredits(meta: MetaDetail, video: Video?, channel: Boolean, onSeries: () -> Unit): List<Credit> {
    val uriHandler = LocalUriHandler.current
    return remember(meta.id, meta.cast, meta.directors, meta.links, video?.id, channel) {
        buildList {
            if (channel) return@buildList
            fun names(link: String?, names: Collection<String>, links: Map<String, String>) {
                if (link != null && names.isNotEmpty()) add(Credit(link, link = true))
                names.forEach { name -> add(Credit(name, onClick = links[name]?.let { url -> { uriHandler.openOutside(url) } })) }
            }
            if (video != null) {
                add(Credit("from", link = true))
                add(Credit(meta.name, onClick = onSeries))
                listOfNotNull(video.season?.let(::seasonName), video.episode?.let { "episode $it" }).takeIf { it.isNotEmpty() }?.let { add(Credit(it.joinToString(", ").replaceFirstChar(Char::lowercase), link = true)) }
                return@buildList
            }
            val cast = meta.linksOf("cast")
            names(null, meta.cast.take(2), cast)
            names("with", meta.cast.drop(2).take(2), cast)
            names("directed by", meta.directors.take(2), meta.linksOf("directors", "director"))
            if (meta.directors.isEmpty()) meta.linksOf("writers", "writer").let { names("written by", it.keys.take(2), it) }
        }
    }
}

@Composable
private fun Actions(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, video: Video?, onOpenDownloads: () -> Unit, modifier: Modifier) {
    val state by vm.state.collectAsStateWithLifecycle()
    val starting by remember(streams) { streams.state.map { it.directVideoId }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val offlineFiles by app.offlineFiles.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val series = state.isSeries
    val play = video ?: state.primaryEpisode
    val videoId = play?.id ?: state.primaryVideoId ?: return
    val offline = offlineFiles[offlineKey(meta.id, videoId)]
    val notOut = play != null && state.dates[play.id]?.notOut == true
    val started = !state.channel && meta.resumePositionMs > 0 && (!series || play?.id == meta.resumeVideoId)
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(WordGap), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (offline != null || (!state.fromDevice && !notOut)) DeskButton(
            when {
                started -> "Resume"
                Kinds.isSoundOnly(meta.kind) || LiveTitles.shared.of(meta.id)?.sound == true -> "Listen"
                else -> "Watch"
            } + if (series && video == null) whichEpisode(play, state.season) else "",
            icon = Ph.Play, main = true, busy = starting == videoId,
        ) {
            val target = if (state.channel) channelTargetOf(meta) else targetOf(meta, play)
            // What it was last played with: known for what the page would go on with, and for the video whose streams are shown.
            val last = state.directVideoId == videoId || streams.state.value.let { it.target == target && it.lastKey != null }
            when {
                offline != null -> PlayerLauncher.play(offlineRequest(target, offline))
                started && last -> streams.resume(target)
                else -> streams.watch(target, app.smartPrefs.value.wishFor(target.snapshot, meta.runtime))
            }
        }
        if (state.fromDevice) return@FlowRow
        if (!state.channel && (!series || video != null) && !notOut) Download(app, streams, meta, video, videoId, saved = offline != null, onOpenDownloads)
        if (video != null) {
            if (!notOut || video.watched) WordButton(if (video.watched) "Mark as not watched" else "Mark as watched", if (video.watched) Ph.EyeOff else Ph.Eye) { vm.setWatched(video, !video.watched, app::say) }
        } else {
            WordButton(if (state.inLibrary) "In library" else "Library", if (state.inLibrary) Ph.Check else Ph.Add, enabled = !state.libraryBusy) { vm.toggleLibrary(app::say) }
            meta.trailerUrl?.let { trailer -> WordButton("Trailer", Ph.Trailer) { if (!uriHandler.openOutside(trailer)) app.say("No app can open the trailer") } }
        }
        More(app, vm, streams, meta, video, videoId)
    }
}

/** " episode 3", with its season when another one is shown. */
private fun whichEpisode(video: Video?, shown: Int?): String {
    val number = video?.episode ?: return ""
    return when (video.season) {
        shown, null -> " episode $number"
        0 -> " special $number"
        else -> " season ${video.season}, episode $number"
    }
}

/** The download of a film or of an episode, where the app picks the stream; when none fits, the list says why. */
@Composable
private fun Download(app: AppViewModel, streams: StreamsViewModel, meta: MetaDetail, video: Video?, videoId: String, saved: Boolean, onOpenDownloads: () -> Unit) {
    val picking by app.picking.collectAsStateWithLifecycle()
    val items by rememberDownloads(app, meta.id, videoId) { it.metaId == meta.id && it.videoId == videoId }
    val item = items.firstOrNull()
    when (val arrow = arrowState(item.takeIf { !saved }, done = saved, starting = offlineKey(meta.id, videoId) in picking)) {
        ArrowState.Idle -> WordButton("Download", Ph.Download) {
            val target = targetOf(meta, video)
            app.smartDownload(target.snapshot, meta.runtime) { reason ->
                if (streams.state.value.target == target) streams.notice(reason ?: "No streams were found.") else app.say("${target.title} was not downloaded. ${reason ?: "No streams were found."}")
            }
        }
        ArrowState.Starting -> WordButton("Download", Ph.Download, busy = true) {}
        ArrowState.Queued -> WordButton("Queued", Ph.Clock, onClick = onOpenDownloads)
        is ArrowState.Running -> WordButton("${(arrow.progress * 100).toInt()}%", Ph.Download, onClick = onOpenDownloads)
        is ArrowState.Paused -> WordButton("Paused", Ph.PauseLine) { item?.let { app.resume(it.id) } }
        ArrowState.Failed -> WordButton("Failed", Ph.Retry) { item?.let { app.retry(it.id) } }
        ArrowState.Done -> WordButton("Downloaded", Ph.Check, onClick = onOpenDownloads)
    }
}

/** What there is no room for: the marks, the episodes beside this one, its pages elsewhere, titles like it. */
@Suppress("DEPRECATION") // LocalClipboard takes no plain text on every platform.
@Composable
private fun More(app: AppViewModel, vm: DetailViewModel, streams: StreamsViewModel, meta: MetaDetail, video: Video?, videoId: String) {
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    var open by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf<String?>(null) }
    fun lines(): List<MenuLine> {
        val state = vm.state.value
        val all = ArrayList<MenuLine>()
        if (video != null) {
            // All of the series, the specials last.
            val episodes = (if (state.seasons.isEmpty()) meta.videos else state.seasons.flatMap { s -> meta.videos.filter { it.season == s } }).distinctBy { it.id }
            val at = episodes.indexOfFirst { it.id == video.id }
            episodes.getOrNull(at + 1)?.let { next -> all += MenuLine("Next episode", Ph.Right) { streams.open(targetOf(meta, next)) } }
            episodes.getOrNull(at - 1)?.let { before -> all += MenuLine("Episode before", Ph.Left) { streams.open(targetOf(meta, before)) } }
            markChoices(meta.videos, video, Clock.System.now()).drop(1).forEach { choice ->
                all += MenuLine(choice.label, if (choice.watched) Ph.Eye else Ph.EyeOff) { vm.setWatched(choice.videos, choice.watched, app::say) }
            }
        } else if (state.isSeries) all += seasonMarks(vm, app, state.season)
        else if (!state.channel) {
            // Played again part of the way: in progress, not watched. The mark settles it.
            val watched = state.movieWatched && meta.resumePositionMs <= 0
            all += MenuLine(if (watched) "Mark as not watched" else "Mark as watched", if (watched) Ph.EyeOff else Ph.Eye) { vm.setWatched(null, !watched, app::say) }
        }
        if (video != null || !state.isSeries) app.downloads.value.firstOrNull { it.metaId == meta.id && it.videoId == videoId && it.state != DownloadState.COMPLETED }?.let { item ->
            all += MenuLine("Cancel download", Ph.Close) { cancelling = item.id }
        }
        if (video != null) return all
        meta.imdbUrl?.let { all += MenuLine("Open on IMDb", Ph.Outside) { if (!uriHandler.openOutside(it)) app.say("No browser can open this page") } }
        meta.shareUrl?.let {
            all += MenuLine("Copy link", Ph.Copy) {
                clipboard.setText(AnnotatedString(it))
                app.say("Link copied")
            }
        }
        meta.linksOf("similar").entries.take(6).forEachIndexed { i, (name, url) -> all += MenuLine("Similar: $name", Ph.Film, apart = i == 0) { uriHandler.openOutside(url) } }
        return all
    }
    if (remember(meta, video) { lines().isEmpty() }) return
    Box(Modifier.reaches(15.dp)) {
        SquareButton(Ph.More, "More", size = 54.dp) { open = true }
        DeskMenu(open, onDismiss = { open = false }, lines = ::lines)
    }
    cancelling?.let { id ->
        AskFirst("Cancel this download?", yes = "Cancel download", no = "Keep", onNo = { cancelling = null }) {
            cancelling = null
            app.cancel(id)
        }
    }
}
