package dev.streamdl.app.ui.tv

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.LocalPlatformContext
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.Sample
import dev.streamdl.app.ui.common.formatEta
import dev.streamdl.app.ui.common.isInMemory
import dev.streamdl.app.ui.common.smallOf
import dev.streamdl.app.ui.episodes.newEpisodesText
import dev.streamdl.app.ui.theme.Letters
import dev.streamdl.app.ui.theme.brightnessOf
import dev.streamdl.app.ui.theme.glowOf
import dev.streamdl.app.ui.theme.isPlain
import dev.streamdl.app.ui.theme.lettersOf
import dev.streamdl.app.ui.theme.poster
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toPath

/** "S1 E2", as a television says it from afar. */
fun episodeWords(season: Int?, episode: Int?): String? = if (season == null || episode == null) null else if (season == 0) "Special $episode" else "S$season E$episode"

/** What a title card says, wherever the title comes from. */
data class Front(
    val id: String,
    val kind: String,
    val name: String,
    val background: String? = null,
    val poster: String? = null,
    val logo: String? = null,
    val facts: List<String> = emptyList(),
    /** The name of the episode that is on, after the facts' first one. */
    val episode: String? = null,
    val rating: String? = null,
    val description: String? = null,
) {
    /** A channel's picture is its logo: shown whole, and not as lettering. */
    val onAir: Boolean get() = Kinds.hasLogo(kind)
    val still: String? get() = background?.takeIf { it.isNotBlank() }
}

private val ImdbId = Regex("tt\\d+")
private val PosterPart = Regex("/poster/[a-z]+/")

/** Catalogs of other addons have a poster and no still. The one on Stremio's own server goes by the title's IMDb number. */
internal fun stillOf(id: String, kind: String) = if (!Kinds.isOnAir(kind) && ImdbId.matches(id)) "https://images.metahub.space/background/medium/$id/img" else null

internal fun logoOf(id: String, kind: String) = stillOf(id, kind)?.replace("/background/", "/logo/")

fun MetaPreview.front() = Front(
    id, kind, name, background?.takeIf { it.isNotBlank() } ?: stillOf(id, kind), poster, logo?.takeIf { it.isNotBlank() } ?: logoOf(id, kind),
    if (Kinds.isOnAir(kind)) listOfNotNull("On air".takeIf { Kinds.isForListening(kind) }) + genres.take(1) else listOfNotNull(releaseInfo?.trimEnd('-', '–') ?: year?.toString()) + genres.take(1), rating = imdbRating?.takeIf { it.isNotBlank() }, description = description?.words(),
)

/** [known]: the same title in a catalog, which has more to say. */
fun LibraryItem.front(known: MetaPreview? = null): Front {
    val left = if (durationMs > positionMs && positionMs > 0) formatEta((durationMs - positionMs) / 1000) else null
    // The server that has the poster has the still and the lettering beside it.
    val beside = poster?.takeIf { "/poster/" in it && it.endsWith("/img") }
    fun next(what: String) = beside?.replace(PosterPart, "/$what/medium/")
    return Front(
        id, kind, name, known?.background ?: next("background"), poster, known?.logo?.takeIf { it.isNotBlank() } ?: next("logo") ?: logoOf(id, kind),
        listOfNotNull(episodeWords(season, episode), left, newEpisodesText(newEpisodes).takeIf { newEpisodes > 0 && left == null }, "Watched".takeIf { timesWatched > 0 && left == null && newEpisodes == 0 }).ifEmpty { listOfNotNull(known?.releaseInfo) }, rating = known?.imdbRating?.takeIf { it.isNotBlank() }, description = known?.description?.words(),
    )
}

/** A picture of the episode that is on, from the server Stremio's own catalog takes them from; null: a film, or a title of another addon. */
fun LibraryItem.episodeStill(): String? {
    val season = season ?: return null
    val episode = episode ?: return null
    return if (ImdbId.matches(id)) "https://episodes.metahub.space/$id/$season/$episode/w780.jpg" else null
}

/** A title's own lettering. [ratio]: its width by its height; what is empty around it, in parts of the whole, is left out. */
class Lettering(val source: String, val letters: Letters, val ratio: Float, val left: Float, val top: Float, val right: Float, val bottom: Float, /** How much of it is letters: thin ones may be larger. */ val filled: Float, /** It has no colour of its own. */ val plain: Boolean = false, /** It fills its picture: there is nothing to see through. */ val solid: Boolean = false, /** The one colour it stands on. */ val ground: Color? = null)

/** A [front] with what was found in its pictures. */
class Card(val front: Front, val shot: Shot, val lettering: Lettering?)

private const val KEPT = 200

/** What was found, by the picture's address; null: there is nothing to see in it. */
private class Found<T : Any> {
    private val found = LinkedHashMap<String, T?>()
    operator fun contains(source: String) = source in found
    operator fun get(source: String): T? = found[source]
    operator fun set(source: String, what: T?) {
        if (found.size >= KEPT) found.remove(found.keys.first())
        found[source] = what
    }
}

private val shots = Found<Shot>()
private val letterings = Found<Lettering>()

/** (Another name when other things are looked for, or found in another way.) */
private val kept by lazy { Kept(Platform.current.imageCacheDir.toPath() / "seen-1") }

private fun Color?.said(): Any = this?.toArgb() ?: "-"
private fun List<String>.flag(at: Int) = this[at] == "true"
private fun List<String>.color(at: Int) = this[at].toIntOrNull()?.let { Color(it) }

/** What [Kept] has of it, and back; null: that is no such line. */
internal fun Lettering.numbers(): List<Any> = listOf(letters, ratio, left, top, right, bottom, filled, plain, solid, ground.said())
internal fun letteringFrom(source: String, n: List<String>): Lettering? = runCatching {
    Lettering(source, Letters.valueOf(n[0]), n[1].toFloat(), n[2].toFloat(), n[3].toFloat(), n[4].toFloat(), n[5].toFloat(), n[6].toFloat(), n.flag(7), n.flag(8), n.color(9))
}.getOrNull()

internal fun Shot.numbers(): List<Any> = listOf(shift, subject, bright, glow.said())
internal fun shotFrom(front: Front, n: List<String>): Shot? = runCatching {
    Shot(front.still, front.poster, n[0].toFloat(), n[1].toFloat(), n.flag(2), n.color(3))
}.getOrNull()

private suspend fun sample(source: String?, width: Int, height: Int): Sample? = if (source.isNullOrBlank()) null else try {
    Platform.current.sample(source, width, height)
} catch (t: Throwable) {
    if (t is CancellationException) throw t
    null
}

internal fun letteringOf(source: String, sample: Sample): Lettering? {
    val letters = lettersOf(sample.pixels) ?: return null
    var left = sample.width
    var top = sample.height
    var right = -1
    var bottom = -1
    var filled = 0
    for (y in 0 until sample.height) for (x in 0 until sample.width) if (sample.pixels[y * sample.width + x] ushr 24 > 26) {
        filled++
        left = minOf(left, x)
        right = maxOf(right, x)
        top = minOf(top, y)
        bottom = maxOf(bottom, y)
    }
    if (right < left) return null
    val width = right - left + 1
    val height = bottom - top + 1
    // A speck in an empty picture would be drawn many times the size of the screen.
    if (width * 16 < sample.width || height * 16 < sample.height || width * height * 33 < sample.pixels.size) return null
    return Lettering(
        source, letters, width / height.toFloat(), left / sample.width.toFloat(), top / sample.height.toFloat(), 1 - (right + 1) / sample.width.toFloat(), 1 - (bottom + 1) / sample.height.toFloat(),
        filled / (width * height).toFloat(), isPlain(sample.pixels), solid = filled > sample.pixels.size * 0.97f, ground = groundOf(sample.width, sample.height, sample.pixels),
    )
}

/** The colour along the edge of a picture, where that is one colour and solid. */
internal fun groundOf(width: Int, height: Int, pixels: IntArray): Color? {
    val edge = buildList {
        for (x in 0 until width) { add(pixels[x]); add(pixels[(height - 1) * width + x]) }
        for (y in 0 until height) { add(pixels[y * width]); add(pixels[y * width + width - 1]) }
    }
    if (edge.isEmpty() || edge.any { it ushr 24 < 250 }) return null
    fun mean(shift: Int) = edge.sumOf { it ushr shift and 255 } / edge.size
    val (r, g, b) = Triple(mean(16), mean(8), mean(0))
    val far = edge.count { kotlin.math.abs((it ushr 16 and 255) - r) + kotlin.math.abs((it ushr 8 and 255) - g) + kotlin.math.abs((it and 255) - b) > 48 }
    return if (far < edge.size / 12) Color(r, g, b) else null
}

/** The picture stands this much further right at most: then its left edge is under the words. */
private const val MOST_SHIFT = 93f
private const val LEAST_SHIFT = 24f

/** What a picture is of should begin where the words end. Faces and people are busy places, a sky or a wall is not. */
internal fun shotOf(front: Front, sample: Sample?): Shot {
    if (sample == null) return Shot(front.still, front.poster)
    val (width, height) = sample.width to sample.height
    fun apart(a: Int, b: Int) = kotlin.math.abs((a ushr 16 and 255) - (b ushr 16 and 255)) + kotlin.math.abs((a ushr 8 and 255) - (b ushr 8 and 255)) + kotlin.math.abs((a and 255) - (b and 255))
    val change = FloatArray(width * height) { at ->
        val x = at % width
        val y = at / width
        ((if (x > 0) apart(sample.pixels[at], sample.pixels[at - 1]) else 0) + (if (y > 0) apart(sample.pixels[at], sample.pixels[at - width]) else 0)).toFloat()
    }
    val usual = change.sorted()[change.size / 2]
    val columns = FloatArray(width)
    for (y in 0 until height * 12 / 18) for (x in 0 until width) columns[x] += (change[y * width + x] - usual).coerceAtLeast(0f)
    val all = columns.sum()
    if (all <= 0f) return Shot(front.still, front.poster)
    var middle = 0f
    columns.forEachIndexed { x, much -> middle += (x + 0.5f) / width * much }
    middle /= all
    // Something stands at the right edge: it must not be pushed out of the picture.
    val atTheEdge = columns.takeLast(width / 8).sum() / all
    val shift = (((0.62f - middle) * 960).coerceIn(0f, MOST_SHIFT) * if (atTheEdge < 0.07f) 1f else 0.45f).takeIf { it >= LEAST_SHIFT } ?: 0f
    return Shot(front.still, front.poster, shift, subject = middle.coerceIn(0f, 1f), bright = shift > 0f || brightnessOf(width, height, sample.pixels).bright)
}

private suspend fun letteringOf(logo: String?): Lettering? {
    if (logo.isNullOrBlank()) return null
    if (logo in letterings) return letterings[logo]
    val known = kept.get(logo)
    if (known != null) return letteringFrom(logo, known).also { letterings[logo] = it }
    val sample = sample(logo, 160, 80) ?: return null
    return withContext(Dispatchers.Default) { letteringOf(logo, sample) }.also {
        letterings[logo] = it
        kept.put(logo, it?.numbers() ?: listOf("-"))
    }
}

/** What was seen of a title's lettering. [done] without any: the name has to be written. */
internal class Looked(val lettering: Lettering?, val done: Boolean)

@Composable
internal fun rememberLettering(logo: String?): Looked {
    var looked by remember(logo) { mutableStateOf(Looked(logo?.let { letterings[it] }, logo.isNullOrBlank() || logo in letterings)) }
    LaunchedEffect(logo) { if (!looked.done) looked = Looked(letteringOf(logo), true) }
    return looked
}

private suspend fun shotOf(front: Front): Shot {
    if (front.onAir) return Shot(null, front.poster, channel = channelName(front.name).name)
    val key = "${front.still}|${front.poster}"
    shots[key]?.let { return it }
    kept.get(key)?.let { shotFrom(front, it) }?.let { return it.also { shots[key] = it } }
    // (The smallest there is: a title waits for what is found in it.)
    val still = front.still?.let { source -> listOfNotNull(smallOf(source), quickStill(source), source).firstNotNullOfOrNull { sample(it, 32, 18) } }
    // (No still, or an address where there is none.)
    val shot = if (still != null) withContext(Dispatchers.Default) { shotOf(front, still) } else Shot(null, front.poster, glow = if (front.poster == null) inkOf(front.name).window else sample(front.poster, 32, 32)?.let { withContext(Dispatchers.Default) { glowOf(it.pixels) } })
    // (Not when there was a still and it did not come: next time it may.)
    if (still != null || (front.still == null && shot.glow != null)) kept.put(key, shot.numbers())
    return shot.also { shots[key] = it }
}

internal suspend fun cardOf(front: Front): Card = coroutineScope {
    val lettering = async { if (front.onAir) null else letteringOf(front.logo) }
    val shot = shotOf(front)
    Card(front, shot, lettering.await())
}

/** What a title shows first when the remote comes to it: its lettering, a small still, and what is to be found in them. */
private suspend fun prepare(context: PlatformContext, front: Front) {
    if (front.onAir) return
    cardOf(front)
    front.still?.let { glanceRequest(context, it) }?.let { SingletonImageLoader.get(context).execute(it) }
}

/** The title that has the screen. One for each page, and still the same when the page is come back to. */
class Spotlight : ViewModel() {
    private var on by mutableStateOf<Front?>(null)
    var wanted: Front?
        get() = on
        set(title) = light(title) { emptyList() }

    /** What is around it in its row, and the title the remote came from. */
    internal var near: () -> List<Front> = { emptyList() }
        private set
    internal var from: Front? = null
        private set

    internal fun light(title: Front?, near: () -> List<Front>) {
        if (title != on) from = on
        this.near = near
        on = title
    }

    var shown by mutableStateOf<Card?>(null)
        internal set

    private val ready = HashSet<String>()

    /** What [titles] show first is fetched, once, also when the remote has gone on: it may come to them all the same. */
    internal fun makeReady(context: PlatformContext, titles: List<Front>) = titles.forEach { if (ready.add(it.id)) viewModelScope.launch { prepare(context, it) } }
}

/** While a row runs past under the remote the title stays: it changes when the remote stops. */
private const val SETTLED_MS = 160L

/** After so long on a title the stills around it are fetched whole, and after so long it may be the one that is opened. */
internal const val NEAR_MS = 400L
private const val RESTS_MS = 500L

private val rests = MutableStateFlow<Front?>(null)

/** The title in a row the remote has been on for a while: it may be opened next. Never a channel, and nothing on a title's own page. */
internal val resting: StateFlow<Front?> = rests

/** Lettering that takes longer than this is not waited for: the name stands there in our own. */
private const val PATIENCE_MS = 400L

/** What stands behind the page follows what the remote is on; [first] until it is on something. */
@Composable
fun rememberSpotlight(first: Front? = null, plan: Plan = Plan.Home): Spotlight {
    val spotlight = viewModel { Spotlight() }
    Follows(spotlight, first, plan)
    return spotlight
}

/** By itself: only this is composed again with every title, and not the page. */
@Composable
private fun Follows(spotlight: Spotlight, first: Front?, plan: Plan) {
    val front = spotlight.wanted ?: first
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    LaunchedEffect(front) {
        if (front == null || spotlight.shown?.front == front) return@LaunchedEffect
        if (spotlight.shown != null) delay(SETTLED_MS)
        coroutineScope {
            // The whole picture is on its way while a small one is looked at.
            val whole = front.still?.takeIf { !front.onAir }?.let {
                launch {
                    FirstPictures.coming(it)?.join()
                    SingletonImageLoader.get(context).execute(stillRequest(context, it, density))
                }
            }
            val card = async { cardOf(front).also { it.shot.coming = whole } }
            spotlight.shown = withTimeoutOrNull(PATIENCE_MS) { card.await() } ?: Card(front, Scene.card?.takeIf { it.front.id == front.id }?.shot ?: Shot.None, null).also { spotlight.shown = it }.let {
                // (Late lettering stays away: it would take the place of words that are being read.)
                Card(front, card.await().shot, null)
            }
        }
    }
    val on = spotlight.wanted?.takeIf { LocalInFront.current && plan != Plan.Film && plan != Plan.Series }
    LaunchedEffect(on) {
        if (on == null) return@LaunchedEffect
        launch {
            val shown = snapshotFlow { spotlight.shown }.first { it?.front == on && it.shot !== Shot.None }
            val next = inTravel(spotlight.near(), on, spotlight.from)
            // (Little, and for all of them: the next one is there when the remote is.)
            spotlight.makeReady(context, next)
            delay(NEAR_MS)
            // (Its own still goes before.)
            shown?.shot?.coming?.join()
            fetchStills(context, density, next)
        }
        if (on.onAir) return@LaunchedEffect
        delay(RESTS_MS)
        rests.value = on
        try {
            awaitCancellation()
        } finally {
            rests.compareAndSet(on, null)
        }
    }
    Show(spotlight.shown, if (spotlight.shown == null && front == null) Plan.Dark else plan)
}

/** Onto the device only, one after the other: most of them are never looked at, and pictures in memory would go for them. */
@OptIn(ExperimentalCoilApi::class)
private suspend fun fetchStills(context: PlatformContext, density: Density, fronts: List<Front>) {
    for (front in fronts) {
        val still = front.still?.takeIf { !front.onAir && !isInMemory(context, it) } ?: continue
        SingletonImageLoader.get(context).execute(stillRequest(context, still, density).newBuilder().memoryCachePolicy(CachePolicy.DISABLED).decoderFactory(BlackholeDecoder.Factory()).build())
    }
}

/** The titles [near] this one, a part of its row from left to right, as the remote will come to them if it goes on as it came [from]. */
internal fun inTravel(near: List<Front>, on: Front, from: Front?): List<Front> {
    val came = near.indexOfFirst { it.id == from?.id }
    val at = if (came >= 0) came else near.indexOfFirst { it.id == on.id }
    val left = near.take(at.coerceAtLeast(0)).asReversed()
    val right = near.drop(at + 1)
    // (Seen from the one it came from, there is more of the row on the side it went to.)
    return (if (came >= 0 && left.size > right.size) left + right else right + left).filter { it.id != on.id }
}

val LocalSpotlight = staticCompositionLocalOf<Spotlight?> { null }

/** What the remote is on takes the title card. [near]: two or so on each side of it in its row, from left to right; asked for when the remote rests there. */
fun Modifier.spotlit(front: Front?, near: () -> List<Front> = { emptyList() }): Modifier = if (front == null) this else composed {
    val spotlight = LocalSpotlight.current ?: return@composed this
    onFocusChanged { if (it.hasFocus) spotlight.light(front, near) }
}

/** (Some descriptions begin with a score: "Rotten Tomatoes: 81% / When a disease ...". The score has its own place.) */
private val LeadingScore = Regex("^Rotten Tomatoes: \\d+% / ")
private fun String.words() = trim().replace(LeadingScore, "")
