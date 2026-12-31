package dev.streamdl.app.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.TextButton
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Speed
import dev.streamdl.app.ui.icons.Subtitles
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import dev.streamdl.app.ui.tv.ClockText
import dev.streamdl.app.ui.tv.LetteringPicture
import dev.streamdl.app.ui.tv.PanelLine
import dev.streamdl.app.ui.tv.PanelRow
import dev.streamdl.app.ui.tv.QualityTag
import dev.streamdl.app.ui.tv.SidePanel
import dev.streamdl.app.ui.tv.channelName
import dev.streamdl.app.ui.tv.clockAt
import dev.streamdl.app.ui.tv.episodeWords
import dev.streamdl.app.ui.tv.logoOf
import dev.streamdl.app.ui.tv.rememberLettering
import kotlin.time.Clock
import kotlinx.coroutines.delay

/** The keys under the film, and the line above them. */
enum class TvKey { Line, StartOver, Episodes, Next, Versions, Back, Play, Forward, Subtitles, Sound, Speed, Fit, Elsewhere }

/** How a picture of another shape stands on the screen. */
enum class PictureFit(val words: String) { Whole("Whole picture"), Fill("Fill the screen"), Stretch("Stretch") }

/** Where the film is, asked for while the controls are shown. */
data class TvPlace(val positionMs: Long, val bufferedMs: Long, val durationMs: Long, val playing: Boolean, val speed: Float)

/** What the player says of itself to its controls. Main thread only. */
class TvFilm {
    var kind by mutableStateOf("")
    var name by mutableStateOf("")
    var logo by mutableStateOf<String?>(null)
    /** "S1 E3", and what the episode is called. */
    var code by mutableStateOf<String?>(null)
    var episode by mutableStateOf<String?>(null)
    var playing by mutableStateOf(true)
    var subtitlesOn by mutableStateOf(false)
    /** There is a sound track. */
    var sounds by mutableStateOf(false)
    var fit by mutableStateOf(PictureFit.Whole)

    /** The key the remote goes to, each time [asked] grows. */
    var key by mutableStateOf(TvKey.Play)
        private set
    var asked by mutableIntStateOf(0)
        private set

    /** The part of the sound and speed panel it was opened for. */
    var forSpeed by mutableStateOf(false)
    var episodesOpen by mutableStateOf(false)

    fun goTo(key: TvKey) {
        this.key = key
        asked++
    }

    fun shows(request: PlayRequest) {
        kind = request.kind
        name = request.title
        logo = logoOf(request.metaId, request.kind)
        code = episodeWords(request.season, request.episode)
        // "S01E03 - Lord Snow"
        episode = if (code != null) request.subtitle?.substringAfter(" - ", "")?.takeIf { it.isNotBlank() } else request.subtitle
    }
}

/** What the keys do. */
class TvDoes(
    val place: () -> TvPlace, val seekTo: (Long) -> Unit, val playPause: () -> Unit, val step: (forward: Boolean) -> Unit, val fit: () -> Unit,
    val subtitles: () -> Unit, val sound: () -> Unit, val speed: () -> Unit, val elsewhere: () -> Unit,
    val episodes: () -> Unit, val leaveEpisodes: () -> Unit,
)

private val Night = Color(0xFF060504)
private val KeyPaper = Color(0xFFE9E1D6)
private val Quiet = Color(0xFFD8D0C5)

/** Dark enough under the words over any film, and nothing of it where the faces are. */
private fun CacheDrawScope.shades(): DrawResult {
    val above = Brush.verticalGradient(0f to Night.copy(alpha = 0.77f), 0.2f to Night.copy(alpha = 0.77f), 1f to Night.copy(alpha = 0f), startY = 0f, endY = 120.dp.toPx())
    val top = 200.dp.toPx()
    val below = Brush.verticalGradient(0f to Night.copy(alpha = 0f), 240f / 340 to Night.copy(alpha = 0.93f), 1f to Night.copy(alpha = 0.93f), startY = top, endY = size.height)
    return onDrawBehind {
        drawRect(above, size = Size(size.width, 120.dp.toPx()))
        drawRect(below, topLeft = Offset(0f, top), size = Size(size.width, size.height - top))
    }
}

private const val STEP_MS = 10_000L

/** One line for the film, one for the time, one row of keys: the lit one says what it does. [onVersions]: null where there is only this one. */
@Composable
fun TvControls(
    film: TvFilm, does: TvDoes, alpha: () -> Float, live: Boolean, seeks: Boolean, hasNext: Boolean, hasEpisodes: Boolean, onNext: () -> Unit, onVersions: (() -> Unit)?, onGoLive: (() -> Unit)?, elsewhere: Boolean,
) {
    var place by remember { mutableStateOf(does.place()) }
    // Where the remote is moving to on the line: the film follows when it stops.
    var target by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(does) {
        while (true) {
            place = does.place()
            delay(250)
        }
    }
    val moved = remember { MovedLine() }
    fun settle() = moved.take(film)?.let(does.seekTo)
    LaunchedEffect(target) {
        if (target == null) return@LaunchedEffect
        delay(280)
        settle()
        delay(600)
        target = null
    }
    // The controls go before it stopped: the film follows all the same.
    DisposableEffect(does) { onDispose { settle() } }
    val spots = remember { TvKey.entries.associateWith { FocusRequester() } }
    LaunchedEffect(film.asked) {
        for (i in 0 until 6) {
            withFrameNanos { }
            if (runCatching { spots.getValue(film.key).requestFocus() }.getOrDefault(false)) break
        }
    }
    fun Modifier.at(key: TvKey) = focusRequester(spots.getValue(key))
    Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha() }.drawWithCache { shades() }) {
        ClockText(Modifier.align(Alignment.TopEnd).padding(end = 56.dp, top = 28.dp))
        // The name and what is known of it, bottom to the line.
        Box(Modifier.padding(start = 56.dp).height(if (seeks) 372.dp else 412.dp), contentAlignment = Alignment.BottomStart) { FilmName(film) }
        Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 56.dp, top = if (seeks) 382.dp else 420.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            val style = MaterialTheme.typography.labelMedium
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (live) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).drawBehind { drawCircle(if (onGoLive == null) Stage.Lamp else Stage.Mid) })
                    Text(if (onGoLive == null) "Live" else "Behind live", style = style, maxLines = 1)
                }
                film.code?.let { Text(it, style = style, maxLines = 1) }
                film.episode?.let { Text(it, Modifier.weight(1f, fill = false), style = style.copy(fontWeight = FontWeight.Medium), color = Quiet, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (live) channelName(film.name).quality?.let { QualityTag(it) }
            }
            if (!live && place.durationMs > 0) {
                val left = ((place.durationMs - (target ?: place.positionMs)) / place.speed.coerceAtLeast(0.1f)).toLong()
                Text("Ends at ${clockAt(Clock.System.now().toEpochMilliseconds() + left)}", style = style.copy(fontWeight = FontWeight.Medium), color = Quiet, maxLines = 1)
            }
        }
        if (seeks) {
            TimeLine(place, target, Modifier.at(TvKey.Line), onOk = { if (settle() == null) does.playPause() }) { by ->
                if (place.durationMs <= 0) return@TimeLine does.step(by > 0)
                val to = ((target ?: place.positionMs) + by).coerceIn(0, (place.durationMs - 1000).coerceAtLeast(0))
                moved.to(to, film)
                target = to
            }
            if (!live && place.durationMs > 0) Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 56.dp, top = 426.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                val at = target ?: place.positionMs
                Text(clockOf(at), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                Text("${clockOf((place.durationMs - at).coerceAtLeast(0))} left", style = MaterialTheme.typography.labelMedium, color = Quiet, maxLines = 1)
            }
        }
        // The three groups keep their places: a key that opens to its word moves only its own neighbours.
        Row(Modifier.padding(start = 47.dp, top = 458.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onGoLive != null) FilmKey(House.live, "Go live", { onGoLive(); film.goTo(TvKey.Play) }, Modifier.at(TvKey.StartOver))
            else if (seeks && !live) FilmKey(House.restart, "Start over", { does.seekTo(0) }, Modifier.at(TvKey.StartOver))
            if (hasEpisodes) FilmKey(House.episodes, "Episodes", does.episodes, Modifier.at(TvKey.Episodes))
            // (Here and not after "Forward": the words of the keys at the right open over that place.)
            if (hasNext) FilmKey(House.next, "Next episode", onNext, Modifier.at(TvKey.Next))
            if (onVersions != null) FilmKey(House.film, "Versions", onVersions, Modifier.at(TvKey.Versions))
        }
        if (seeks) FilmKey(House.back10, "Back 10 seconds", { does.step(false) }, Modifier.padding(start = 374.dp, top = 458.dp).at(TvKey.Back), sign = 30.dp, opens = false)
        FilmKey(
            if (film.playing) House.pause else House.play, if (film.playing) "Pause" else "Play", does.playPause, Modifier.padding(start = 450.dp, top = 450.dp).at(TvKey.Play), size = 60.dp, sign = 32.dp, opens = false,
        )
        if (seeks) FilmKey(House.forward10, "Forward 10 seconds", { does.step(true) }, Modifier.padding(start = 542.dp, top = 458.dp).at(TvKey.Forward), sign = 30.dp, opens = false)
        Row(Modifier.align(Alignment.TopEnd).padding(end = 47.dp, top = 458.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilmKey(if (film.subtitlesOn) House.subtitlesOn else House.subtitles, "Subtitles", does.subtitles, Modifier.at(TvKey.Subtitles))
            if (film.sounds) FilmKey(House.audio, "Sound", does.sound, Modifier.at(TvKey.Sound))
            if (!live) FilmKey(House.speed, "Speed", does.speed, Modifier.at(TvKey.Speed))
            FilmKey(House.fit, if (film.fit == PictureFit.Whole) "Picture fit" else film.fit.words, does.fit, Modifier.at(TvKey.Fit))
            if (elsewhere) FilmKey(House.external, "Another app", does.elsewhere, Modifier.at(TvKey.Elsewhere))
        }
    }
}

@Composable
private fun FilmName(film: TvFilm) {
    val looked = rememberLettering(film.logo)
    val lettering = looked.lettering
    if (lettering != null) return LetteringPicture(lettering, film.name, area = 6200f, mostWide = 300.dp, mostHigh = 62.dp)
    // (Not the words first and the lettering a moment later.)
    if (!looked.done) return
    val words = (if (Kinds.hasLogo(film.kind)) channelName(film.name).name else film.name).uppercase()
    Text(words, Modifier.widthIn(max = 420.dp), style = posterFor(words, poster(34, 30)), maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun FilmKey(icon: ImageVector, word: String, onClick: () -> Unit, modifier: Modifier, size: Dp = 44.dp, sign: Dp = 26.dp, opens: Boolean = true) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.height(size).widthIn(min = size).lit(on, corner = size / 2).clickable(touches, null, role = Role.Button, onClickLabel = word, onClick = onClick).semantics { contentDescription = word },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Box(Modifier.size(size), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(sign), tint = shade(KeyPaper)) }
            if (opens) AnimatedVisibility(on, enter = expandHorizontally(tween(160)) + fadeIn(tween(160)), exit = shrinkHorizontally(tween(140)) + fadeOut(tween(90))) {
                Text(word, Modifier.padding(end = 20.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** Where the line was moved to and the film is not yet, of the video it was moved in. */
private class MovedLine {
    private var to: Long? = null
    private var code: String? = null

    fun to(ms: Long, film: TvFilm) {
        to = ms
        code = film.code
    }

    fun take(film: TvFilm): Long? = to.takeIf { code == film.code }.also { to = null }
}

/** How far the film is. Left and right move it, faster the longer they are held. */
@Composable
private fun TimeLine(place: TvPlace, target: Long?, modifier: Modifier, onOk: () -> Unit, onMove: (Long) -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    var held by remember { mutableIntStateOf(0) }
    val knob by animateFloatAsState(if (on) 20f else 14f, tween(140), label = "knob")
    Box(
        Modifier.padding(start = 56.dp, end = 56.dp, top = 402.dp).then(modifier).fillMaxWidth().height(28.dp)
            .onPreviewKeyEvent { event ->
                val way = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) {
                    held++
                    onMove(way * STEP_MS * (if (held > 30) 6 else if (held > 12) 3 else 1))
                } else {
                    held = 0
                }
                true
            }
            .clickable(touches, null, onClick = onOk).semantics { contentDescription = "Position" }
            .drawBehind {
                val high = 4.dp.toPx()
                val top = (size.height - high) / 2
                val round = CornerRadius(high / 2)
                fun part(until: Float, color: Color) = drawRoundRect(color, Offset(0f, top), Size(size.width * until.coerceIn(0f, 1f), high), round)
                part(1f, Stage.Paper.copy(alpha = 0.3f))
                val whole = place.durationMs.toFloat()
                if (whole <= 0) return@drawBehind
                val at = ((target ?: place.positionMs) / whole).coerceIn(0f, 1f)
                part(place.bufferedMs / whole, Stage.Paper.copy(alpha = 0.3f))
                part(at, Stage.Lamp)
                val middle = Offset(size.width * at, size.height / 2)
                if (on) drawCircle(Brush.radialGradient(listOf(Stage.Lamp.copy(alpha = 0.5f), Stage.Lamp.copy(alpha = 0f)), middle, 24.dp.toPx()), 24.dp.toPx(), middle)
                drawCircle(Color(0xFFFDE7D0), knob.dp.toPx() / 2, middle)
            },
    )
}

/** "21:07", "1:02:45". */
internal fun clockOf(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (seconds >= 3600) "${seconds / 3600}:${two(seconds / 60 % 60)}:${two(seconds % 60)}" else "${seconds / 60}:${two(seconds % 60)}"
}

/** Subtitles, or sound and speed: beside the film, which goes on. */
@Composable
fun TvPlayerPanel(
    menu: PlayerMenu, content: PlayerMenuContent, speedFirst: Boolean, look: SubtitleLook,
    onSubtitle: (Int) -> Unit, onAudio: (Int) -> Unit, onSpeed: (Float) -> Unit, otherPlayer: String?, onOtherPlayer: () -> Unit, onDismiss: () -> Unit, soundDelay: SoundDelay?,
) {
    if (menu == PlayerMenu.SUBTITLES) return SubtitlePanel(content, look, onSubtitle, onDismiss)
    // (One track alone is nothing to choose, but it can be late.)
    val sounds = content.audio.isNotEmpty() || soundDelay != null
    SidePanel(if (sounds) "Sound" else if (content.speeds.isNotEmpty()) "Speed" else "Player", onDismiss, film = true) {
        content.audio.forEach { choice -> TrackRow(choice.title, listOf(choice.detail, choice.format), choice.selected, begins = choice.selected && !speedFirst) { onAudio(choice.id) } }
        if (soundDelay != null) StepRow("Delay", soundDelay.words, onDismiss, begins = !speedFirst && content.audio.none { it.selected }, less = soundDelay.less, more = soundDelay.more, by = soundDelay::by)
        if (sounds && content.speeds.isNotEmpty()) SmallHeading("Speed")
        content.speeds.filter { it >= 0.5f || it == content.speed }.forEach { speed ->
            PanelRow(speedLabel(speed), { onSpeed(speed) }, chosen = speed == content.speed, begins = speed == content.speed && (speedFirst || !sounds))
        }
        if (otherPlayer != null) {
            Spacer(Modifier.height(16.dp))
            PanelRow(otherPlayer, onOtherPlayer, sign = House.external)
        }
    }
}

@Composable
private fun SmallHeading(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp), style = poster(22, 26, 600), color = Stage.Mid, maxLines = 1)

/** A track, and under its name what else is known of it. [inset]: it belongs to the line above. */
@Composable
private fun TrackRow(name: String, facts: List<String?>, chosen: Boolean, begins: Boolean = false, inset: Boolean = false, onClick: () -> Unit) {
    val line = facts.filterNot { it.isNullOrBlank() }.joinToString(", ")
    PanelLine(onClick, if (inset) Modifier.padding(start = 20.dp) else Modifier, begins, height = if (line.isEmpty()) 42.dp else 54.dp) { on ->
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (on || chosen) FontWeight.SemiBold else FontWeight.Medium), color = shade(if (chosen) Stage.Paper else KeyPaper), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = if (on) Stage.InkSoft else Stage.Mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (chosen) Icon(House.check, "Chosen", Modifier.size(20.dp), tint = shade(Stage.Lamp))
    }
}

/** More languages than these that are no favorites stand behind one line. */
private const val FEW_LANGUAGES = 3

/**
 * One line for each language, the favorites first. OK shows its usual subtitles at once, and under it stand all it has.
 * The panel stays: what was chosen is seen beside it.
 */
@Composable
private fun SubtitlePanel(content: PlayerMenuContent, look: SubtitleLook, onChoose: (Int) -> Unit, onDismiss: () -> Unit) {
    val shown = content.languages.firstOrNull { group -> group.versions.any { it.id == content.subtitle } }
    // (What was shown when it was opened: no line goes from under the remote with a choice.)
    val start = remember { shown?.language }
    val none = remember { content.languages.isEmpty() }
    var more by remember { mutableStateOf(false) }
    val (favorites, others) = remember(content.languages) { content.languages.partition { it.own } }
    val (near, far) = remember(content.languages) { others.partition { it.language == start }.let { (near, far) -> if (favorites.isEmpty() && near.isEmpty() || far.size <= FEW_LANGUAGES) others to emptyList() else near to far } }
    val language: @Composable (SubtitleGroup) -> Unit = { group ->
        key(group.language) {
            val on = group.language == shown?.language
            val several = group.versions.size > 1
            PanelRow(group.native, { if (!on) onChoose(group.usual.id) }, value = if (several && !on) "${group.versions.size}" else null, chosen = on, begins = group.language == start)
            if (on && several) group.versions.forEach { version ->
                key(version.id) { TrackRow(version.name, listOf(version.detail, version.format), version.id == content.subtitle, inset = true) { onChoose(version.id) } }
            }
        }
    }
    SidePanel("Subtitles", onDismiss, film = true) {
        if (content.languages.isEmpty()) Text("No subtitles found", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge, color = Stage.Mid)
        else PanelRow("Off", { onChoose(-1) }, chosen = shown == null, begins = start == null && !none)
        if (favorites.isNotEmpty() && others.isNotEmpty()) SmallHeading(FAVORITES)
        favorites.forEach { language(it) }
        if (favorites.isNotEmpty() && near.isNotEmpty()) SmallHeading(OTHER_LANGUAGES)
        near.forEach { language(it) }
        if (far.isNotEmpty()) {
            if (near.isEmpty()) Spacer(Modifier.height(20.dp))
            PanelRow("${far.size} more languages", { more = !more }, sign = if (more) House.down else House.right)
            if (more) far.forEach { language(it) }
        }
        SmallHeading("On the screen")
        val style = look.style
        StepRow("Delay", delayText(look.delayMs), onDismiss, begins = none) { look.onDelay(look.delayMs + it * DELAY_STEP_MS) }
        SizeRow(style.size) { look.onStyle(style.copy(size = it)) }
        look.height?.let { height -> StepRow("Height", "$height%", onDismiss, less = height > 0, more = height < MOST_SUBTITLE_HEIGHT) { look.onHeight((height + it).coerceIn(0, MOST_SUBTITLE_HEIGHT)) } }
        PanelRow("Dark box behind", { look.onStyle(style.copy(background = !style.background)) }, value = if (style.background) "On" else "Off")
    }
}

/** Left and right change it at once: the subtitle beside the panel shows how it looks. */
@Composable
private fun SizeRow(size: SubtitleSize, onSize: (SubtitleSize) -> Unit) {
    val sizes = SubtitleSize.entries
    fun by(step: Int) = sizes.getOrNull(size.ordinal + step)?.let(onSize)
    PanelLine(
        { onSize(sizes[(size.ordinal + 1) % sizes.size]) },
        Modifier.onPreviewKeyEvent { event ->
            val step = if (event.key == Key.DirectionLeft) -1 else if (event.key == Key.DirectionRight) 1 else return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) by(step)
            true
        }.semantics { stateDescription = size.spoken },
    ) { on ->
        Text("Size", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        sizes.forEach { one ->
            val chosen = one == size
            Box(contentAlignment = Alignment.TopCenter) {
                Text(one.label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium), color = if (chosen) shade(Stage.Paper) else if (on) Stage.InkSoft else Stage.Mid, maxLines = 1)
                if (chosen) Box(Modifier.padding(top = 22.dp).size(14.dp, 3.dp).background(shade(Stage.Lamp), CircleShape))
            }
        }
    }
}

/** Left and right change it at once: it is heard, or seen, beside the panel. */
@Composable
private fun StepRow(name: String, words: String, onOk: () -> Unit, begins: Boolean = false, less: Boolean = true, more: Boolean = true, by: (Int) -> Unit) {
    val step by rememberUpdatedState(by)
    PanelLine(
        onOk,
        Modifier.onPreviewKeyEvent { event ->
            val way = if (event.key == Key.DirectionLeft) -1 else if (event.key == Key.DirectionRight) 1 else return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) step(way)
            true
        }.semantics { stateDescription = words },
        begins,
    ) { on ->
        val sign = if (on) Stage.InkSoft else Stage.Mid
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        Icon(House.left, null, Modifier.size(18.dp), tint = sign.copy(alpha = if (less) 1f else 0.3f))
        Text(words, Modifier.width(88.dp), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
        Icon(House.right, null, Modifier.size(18.dp), tint = sign.copy(alpha = if (more) 1f else 0.3f))
    }
}

/** The episodes of the season that plays. OK opens the versions of one. */
@Composable
fun TvEpisodesPanel(videos: List<Video>, season: Int?, playingId: String, onChoose: (Video) -> Unit, onDismiss: () -> Unit) {
    val shown = remember(videos, season) { videos.filter { it.season == season }.sortedBy { it.episode ?: 0 } }
    SidePanel(if (season == null || season == 0) "Episodes" else "Season $season", onDismiss, film = true, scrolls = false) {
        val at = shown.indexOfFirst { it.id == playingId }
        LazyColumn(Modifier.weight(1f), rememberLazyListState((at - 3).coerceAtLeast(0)), contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(shown, key = { it.id }) { video ->
                PanelLine({ if (video.id != playingId) onChoose(video) else onDismiss() }, begins = video.id == playingId) { on ->
                    Text("${video.episode ?: ""}", Modifier.widthIn(min = 22.dp), style = poster(22, 24), color = shade(if (video.id == playingId) Stage.Lamp else Stage.Paper), maxLines = 1)
                    Text(video.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (on || video.id == playingId) FontWeight.SemiBold else FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (video.watched) Icon(House.check, "Watched", Modifier.size(18.dp), tint = shade(Stage.Mid))
                }
            }
        }
    }
}

/** Over the film for as long as the opening titles run. Without the controls OK is enough. */
@Composable
internal fun BoxScope.TvSkip(skipIntro: SkipIntro, controls: Boolean, onSeekTo: (Long) -> Unit, onGone: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val held = touches.hasRemote()
    LaunchedEffect(skipIntro.offered) { if (!skipIntro.offered && controls && held) onGone() }
    AnimatedVisibility(
        skipIntro.offered && (skipIntro.fresh || controls), Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = if (controls) 176.dp else 56.dp), enter = fadeIn(tween(200)), exit = fadeOut(tween(140)),
    ) {
        val on = held || !controls
        Row(
            Modifier.height(44.dp).lit(on, Color(0xD9282320), 22.dp).clickable(touches, null, role = Role.Button) { skipIntro.skip()?.let(onSeekTo) }.padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Lit(on) {
                Icon(House.next, null, Modifier.size(22.dp))
                Text("Skip intro", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

/** What comes after this episode, at the foot of the screen, while this one ends. */
@Composable
internal fun BoxScope.TvNextUp(next: NextUpEpisode, card: NextUpCard, controls: Boolean, onPlay: () -> Unit, onChoose: () -> Unit, onKeepWatching: () -> Unit, onCancel: () -> Unit) {
    if (!controls) MenuBackHandler(onCancel)
    val first = remember { FocusRequester() }
    LaunchedEffect(card::class, controls) {
        if (controls) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    val lift by animateDpAsState(if (controls) 176.dp else 48.dp, tween(220), label = "lift")
    Box(
        Modifier.align(Alignment.BottomEnd).fillMaxWidth().height(320.dp + lift).drawBehind {
            drawRect(Brush.radialGradient(0f to Night.copy(alpha = 0.95f), 0.5f to Night.copy(alpha = 0.86f), 1f to Night.copy(alpha = 0f), center = Offset(size.width - 220.dp.toPx(), size.height - 60.dp.toPx()), radius = 470.dp.toPx()))
        },
        contentAlignment = Alignment.BottomEnd,
    ) {
        Row(Modifier.padding(end = 56.dp, bottom = lift), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            EpisodeArtwork(next.picture, next.showPicture, next.title, Modifier.size(200.dp, 112.dp).clip(RoundedCornerShape(10.dp)), showTitle = false)
            Column(Modifier.width(252.dp).focusGroup()) {
                Text(if (card == NextUpCard.StillThere) "Are you still watching?" else "Next episode", style = poster(26, 28), maxLines = 1)
                Text(next.name.replace(Regex("^S0?(\\d+)E0?(\\d+) - "), "S$1 E$2  "), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val note = when (card) {
                    is NextUpCard.Offer -> card.seconds?.let { "Starts in $it s" }
                    NextUpCard.Choose -> "No version from the same source"
                    NextUpCard.MobileData -> "You are not on Wi-Fi"
                    NextUpCard.Working -> "Getting the episode"
                    NextUpCard.Offline -> "You are offline"
                    NextUpCard.StillThere -> null
                }
                Text(note.orEmpty(), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = Quiet, maxLines = 1)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val begin = Modifier.focusRequester(first)
                    when (card) {
                        is NextUpCard.Offer, NextUpCard.MobileData -> Button(onPlay, begin) { Text("Play now") }
                        NextUpCard.Choose -> Button(onChoose, begin) { Text("Choose") }
                        NextUpCard.Offline -> Button(onPlay, begin) { Text("Try again") }
                        NextUpCard.StillThere -> Button(onKeepWatching, begin) { Text("Keep watching") }
                        NextUpCard.Working -> Unit
                    }
                    TextButton(onCancel, if (card == NextUpCard.Working) begin else Modifier) { Text(if (card == NextUpCard.StillThere) "Stop" else "Cancel") }
                }
            }
        }
    }
}
