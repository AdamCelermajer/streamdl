package dev.streamdl.app.ui.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.FilterChip
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.ModalBottomSheet
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.common.Titled
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.isAppPage
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.loading
import dev.streamdl.app.ui.common.openOutside
import dev.streamdl.app.ui.common.pulse
import dev.streamdl.app.ui.common.rememberPulse
import dev.streamdl.app.ui.common.rememberRemotePlace
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.remotePlace
import dev.streamdl.app.ui.detail.Names
import dev.streamdl.app.ui.detail.TitleAction
import dev.streamdl.app.ui.detail.linksOf
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import kotlin.time.Clock
import kotlinx.coroutines.launch

/** What can be done with an episode, and what there is to say of it. */
internal class EpisodeState(val day: String?, val note: String?, val notOut: Boolean, val actions: List<RowAction>)

/** The big button. [done]: how much of it was seen, [left]: "49 min left". */
internal class PlayState(val label: String, val starting: Boolean, val done: Float, val left: String?, val onPlay: () -> Unit)

private val EpisodeWidth = 200.dp
private val EpisodeHeight = 112.dp

/** A title's page: picture, title and words stay as they were over the row; what can be done takes the place of the row. */
@Composable
internal fun TvTitle(
    meta: MetaDetail, front: Front, ready: Boolean, play: PlayState?, actions: List<TitleAction>, note: String?,
    seasons: List<Int>, season: Int?, onSeason: (Int) -> Unit,
    episodes: List<Video>, next: Video?, stateOf: @Composable (Video) -> EpisodeState, onEpisode: (Video) -> Unit,
) {
    val series = episodes.isNotEmpty() || seasons.size > 1 || (meta.kind == "series" && !ready)
    val spotlight = rememberSpotlight(front, if (series) Plan.Series else Plan.Film)
    val remote = rememberRemotePlace()
    var about by rememberSaveable { mutableStateOf(false) }
    // A series opens at the episode to watch now.
    val opensAt = next != null && episodes.any { it.id == next.id }
    val height = if (series) 40.dp else 44.dp
    Box(Modifier.fillMaxSize()) {
        ClockText(Modifier.align(Alignment.TopEnd).padding(end = TvSide, top = 28.dp))
        Box(Modifier.padding(top = if (series) 246.dp else 314.dp).onFocusChanged { if (it.hasFocus) spotlight.wanted = null }) {
            if (!ready) Row(Modifier.padding(start = TvSide).pulse(rememberPulse()).loading(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Blank(Modifier.size(128.dp, height))
                repeat(4) { Blank(Modifier.size(height)) }
            } else Titled {
                LazyRow(Modifier.fillMaxWidth().focusRestorer(), contentPadding = PaddingValues(horizontal = TvSide), horizontalArrangement = Arrangement.spacedBy(if (series) 12.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (play != null) item(key = "watch") { PlayButton(play, height, Modifier.remotePlace(remote, "watch", first = !opensAt)) }
                    itemsIndexed(actions) { i, action -> RoundAction(action, height, Modifier.remotePlace(remote, "action:$i", first = play == null && i == 0)) }
                    item(key = "about") { RoundAction(TitleAction("About", House.info) { about = true }, height, Modifier.remotePlace(remote, "about", first = play == null && actions.isEmpty())) }
                }
            }
        }
        if (note != null) Text(note, Modifier.padding(start = TvSide, end = TvSide, top = if (series) 60.dp else 376.dp), style = MaterialTheme.typography.bodyMedium, color = Stage.Mid)
        if (series && ready) Episodes(meta, front, seasons, season, onSeason, episodes, next, stateOf, onEpisode, remote, spotlight)
        else if (ready) Billing(meta)
    }
    if (about) AboutPanel(meta) { about = false }
}

@Composable
private fun PlayButton(play: PlayState, height: Dp, modifier: Modifier) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.height(height).lit(on, Stage.Rest, corner = height / 2).clickable(touches, null, role = Role.Button, onClick = play.onPlay).padding(start = 18.dp, end = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (play.starting) CircularProgressIndicator(strokeWidth = 2.dp, color = LocalContentColor.current, modifier = Modifier.size(18.dp)) else Icon(House.play, contentDescription = null, modifier = Modifier.size(24.dp))
            }
            Text(play.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            if (play.left != null) Text(play.left, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium), color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, softWrap = false)
        }
    }
}

/** A sign alone, and its word beside it while the remote is on it. */
@Composable
private fun RoundAction(action: TitleAction, height: Dp, modifier: Modifier) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.alpha(if (action.enabled || on) 1f else 0.6f).height(height).lit(on, Stage.Rest, corner = height / 2)
            .clickable(touches, null, enabled = true, role = Role.Button, onClickLabel = action.does) { if (action.enabled) action.onClick() }
            .semantics {
                contentDescription = action.does ?: action.spoken ?: action.words
                action.state?.let { stateDescription = it }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Box(Modifier.size(height), contentAlignment = Alignment.Center) { action.icon() }
            AnimatedVisibility(on, enter = expandHorizontally(tween(180, easing = Arrive)) + fadeIn(tween(180)), exit = shrinkHorizontally(tween(140)) + fadeOut(tween(90))) {
                Text(action.words, Modifier.padding(end = 20.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun BoxScope.Episodes(
    meta: MetaDetail, front: Front, seasons: List<Int>, season: Int?, onSeason: (Int) -> Unit, episodes: List<Video>, next: Video?,
    stateOf: @Composable (Video) -> EpisodeState, onEpisode: (Video) -> Unit, remote: dev.streamdl.app.ui.common.RemotePlace, spotlight: Spotlight,
) {
    Titled(Modifier.padding(top = 298.dp)) {
        Row(Modifier.height(38.dp).onFocusChanged { if (it.hasFocus) spotlight.wanted = null }, verticalAlignment = Alignment.CenterVertically) {
            val numbers = seasons.count { it > 0 } > 1
            if (numbers) Text("Season", Modifier.padding(start = TvSide, end = 8.dp), style = poster(26, 30, 500), color = Stage.Mid, maxLines = 1)
            LazyRow(Modifier.focusRestorer(), contentPadding = PaddingValues(start = if (numbers) 0.dp else TvSide - 10.dp, end = TvSide), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                items(seasons, key = { it }) { number ->
                    FilterChip(selected = number == season, onClick = { onSeason(number) }, label = { Text(if (number == 0) "Specials" else if (numbers) "$number" else "Season $number") })
                }
            }
        }
        // It begins at the one to watch now.
        val row = key(season) { rememberLazyListState(episodes.indexOfFirst { it.id == next?.id }.coerceAtLeast(0)) }
        LazyRow(Modifier.padding(top = 16.dp).focusRestorer(), state = row, contentPadding = PaddingValues(start = TvSide, end = TvSide, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
            items(episodes, key = { it.id }, contentType = { "episode" }) { video ->
                val state = stateOf(video)
                EpisodeTile(video, state, front.name, front.still, Modifier.passedIn(row, video.id).remotePlace(remote, "episode:${video.id}", first = video.id == next?.id).onFocusChanged {
                    if (it.hasFocus) spotlight.wanted = front.copy(
                        facts = listOfNotNull(episodeWords(video.season, video.episode) ?: video.title, state.day, state.note), episode = video.title.takeIf { video.episode != null && it.isNotBlank() },
                        rating = null, description = video.overview?.takeIf { it.isNotBlank() } ?: front.description,
                    )
                }) { onEpisode(video) }
            }
        }
    }
}

@Composable
private fun EpisodeTile(video: Video, state: EpisodeState, show: String, showPicture: String?, modifier: Modifier, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val menu = rememberRowMenu(state.actions)
    val number = video.episode?.toString().orEmpty()
    Column(Modifier.width(EpisodeWidth)) {
        LitPicture(touches, menu, onClick, modifier.fillMaxWidth().height(EpisodeHeight), named = true) {
            EpisodeArtwork(video.thumbnail, showPicture, show, Modifier.fillMaxSize().alpha(if (state.notOut) 0.45f else 1f), number = "")
            Foot(92.dp)
            Text(number, Modifier.align(Alignment.BottomStart).padding(start = 11.dp, bottom = 5.dp), style = poster(46, 37), maxLines = 1)
            if (video.watched) Icon(House.check, contentDescription = "Watched", tint = Stage.Lamp, modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).size(20.dp))
            else if (video.progress > 0f) SeenLine(video.progress, start = (28 + 20 * number.length).dp, bottom = 12.dp)
        }
        Text(video.title.ifBlank { "Episode $number" }, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(state.day, state.note?.takeIf { it != "Watched" }).joinToString(", "), style = MaterialTheme.typography.bodySmall, color = Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val Minutes = Regex("(\\d{1,3}) ?min")

/** As at the foot of a film's poster: who made it, who is in it, and when it will be over. */
@Composable
private fun BoxScope.Billing(meta: MetaDetail) {
    if (meta.directors.isNotEmpty() || meta.cast.isNotEmpty()) Column(Modifier.padding(start = TvSide, top = 428.dp).width(700.dp)) {
        val writers = remember(meta) { meta.linksOf("writers", "writer").keys.toList() }
        val made = listOfNotNull(("directed by" to meta.directors.take(2)).takeIf { meta.directors.isNotEmpty() }, ("written by" to writers.take(2)).takeIf { writers.isNotEmpty() })
        if (made.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { made.forEach { (label, names) -> Credit(label, names) } }
        if (meta.cast.isNotEmpty()) Credit("with", meta.cast.take(4))
    }
    val minutes = remember(meta.runtime) { meta.runtime?.let { Minutes.find(it)?.groupValues?.get(1)?.toLongOrNull() } } ?: return
    val seen = meta.resumePositionMs
    val ends = Clock.System.now().toEpochMilliseconds() + minutes * 60_000 - seen
    if (ends > 0) Text(
        buildAnnotatedString {
            withStyle(Small) { append("ends at ") }
            append(clockAt(ends))
        },
        Modifier.align(Alignment.TopEnd).padding(end = TvSide, top = 455.dp), style = BillingType, maxLines = 1,
    )
}

private val BillingType get() = poster(22, 27, 600)
private val Small = SpanStyle(color = Stage.Mid, fontSize = 19.sp, fontWeight = FontWeight.Normal)

@Composable
private fun Credit(label: String, names: List<String>) {
    val said = names.joinToString(", ").uppercase()
    Text(
        buildAnnotatedString {
            withStyle(Small) { append("$label ") }
            append(said)
        },
        style = posterFor(said, BillingType), maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** All there is to know, beside the picture. The names lead to what else they did. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutPanel(meta: MetaDetail, onDismiss: () -> Unit) {
    val links = remember(meta) { listOf(meta.linksOf("directors", "director"), meta.linksOf("cast"), meta.linksOf("genres"), meta.linksOf("similar")) }
    ModalBottomSheet(onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val touches = remember { MutableInteractionSource() }
        val reading = touches.hasRemote()
        val step = with(LocalDensity.current) { 90.dp.toPx() }
        var wordsEnd by remember { mutableFloatStateOf(0f) }
        // Up and down go from name to name; where there is none, and in words longer than the panel, they move the page.
        fun moves(event: KeyEvent): Boolean {
            val down = event.key == Key.DirectionDown
            if ((!down && event.key != Key.DirectionUp) || event.type != KeyEventType.KeyDown) return false
            val unread = reading && if (down) wordsEnd > scroll.value + scroll.viewportSize else scroll.value > 0
            if (unread || !focus.moveFocus(if (down) FocusDirection.Down else FocusDirection.Up)) scope.launch { scroll.animateScrollBy(if (down) step else -step) }
            return true
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 54.dp).fillMaxWidth().onPreviewKeyEvent(::moves).verticalScroll(scroll).padding(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("About", style = MaterialTheme.typography.headlineMedium)
            Text(
                meta.description.orEmpty().trim(), Modifier.onPlaced { wordsEnd = it.boundsInParent().bottom }.focusable(true, touches),
                style = MaterialTheme.typography.bodyLarge, color = if (reading) Stage.Paper else Stage.Read,
            )
            if (meta.directors.isNotEmpty()) Fact(if (meta.directors.size > 1) "Directors" else "Director", meta.directors, links[0], onDismiss)
            if (meta.cast.isNotEmpty()) Fact("Cast", meta.cast.take(12), links[1], onDismiss)
            if (meta.genres.isNotEmpty()) Fact(if (meta.genres.size > 1) "Genres" else "Genre", meta.genres, links[2], onDismiss)
            if (links[3].isNotEmpty()) Fact("Similar", links[3].keys.take(8), links[3], onDismiss)
        }
    }
}

/** [names], each of them a key when it leads somewhere ([links]). [onLeave]: it was to another page of the app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Fact(label: String, names: List<String>, links: Map<String, String>, onLeave: () -> Unit) = Column {
    val uriHandler = LocalUriHandler.current
    Text(label, style = MaterialTheme.typography.bodySmall, color = Stage.Mid)
    // The words stand in line with the rest, their light reaches past them.
    FlowRow(Modifier.offset(x = (-12).dp)) {
        names.forEach { name ->
            val url = links[name]
            val touches = remember { MutableInteractionSource() }
            val on = touches.hasRemote()
            Lit(on) {
                Box(Modifier.height(34.dp).then(if (url == null) Modifier else Modifier.lit(on, corner = 17.dp).pressed(touches, null) {
                    if (isAppPage(url)) onLeave()
                    uriHandler.openOutside(url)
                }).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
