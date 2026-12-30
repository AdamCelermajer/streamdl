package dev.streamdl.app.ui.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.MenuBackHandler
import dev.streamdl.app.ui.common.fitted
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.isInMemory
import dev.streamdl.app.ui.common.smallOf
import dev.streamdl.app.ui.icons.Home
import dev.streamdl.app.ui.icons.Search
import dev.streamdl.app.ui.theme.Shade
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// One picture, one title and its words stand behind all pages of a television, and stay where they are while pages come
// and go: opening a title from a row changes what is under them, not them.

/** Where a page's words begin and end. */
val TvSide = 56.dp

/** How a page uses the picture. [name]: the lower edge of the title. */
enum class Plan(internal val name_: Dp, internal val facts: Boolean = true, internal val text: Boolean = true) {
    /** No picture: settings, downloads, a list. */
    Dark(174.dp, false, false),
    Home(174.dp),
    /** Rows under a search field: the title is smaller and lower. */
    Search(222.dp, text = false),
    /** Channels under the large window: the name is large, and lower. */
    Live(184.dp, text = false),
    Film(174.dp),
    Series(138.dp),
    /** Something at the right has the page: the title stands at the lower left. */
    Aside(430.dp, text = false),
    /** Nobody has pressed a key for a while: the picture and the title alone. */
    Quiet(474.dp, facts = false, text = false),
}

/** A picture with what was found in it. */
class Shot(
    val source: String?, val poster: String? = null,
    /** How far to the right it stands, in dp: away from the words. */
    val shift: Float = 0f,
    /** Where in its width the eye goes, from 0 to 1. */
    val subject: Float = 0.6f,
    val bright: Boolean = false, val glow: Color? = null,
    /** The name of a channel: it has the large window in place of a picture. */
    val channel: String? = null,
) {
    /** It is being loaded already. */
    internal var coming: Job? = null

    val pictured: Boolean get() = source != null || poster != null || channel != null

    fun looksLike(other: Shot): Boolean = source == other.source && poster == other.poster && channel == other.channel && (pictured || glow == other.glow)

    companion object {
        val None = Shot(null)
    }
}

/** What is being shown behind the pages. The page in front sets it ([Show]). */
object Scene {
    var plan by mutableStateOf(Plan.Dark)
    internal var card by mutableStateOf<Card?>(null)

    /** A panel at the right is open over the page. */
    var aside by mutableStateOf(false)
    var quiet by mutableStateOf(false)

    /** The menu is seen: not over the lower rows of a page. */
    var menu by mutableStateOf(true)

    /** How many keys have been pressed. */
    internal var presses = 0

    /** Changes with each of them, and with whatever else counts as one ([Watching]). */
    internal var signs by mutableIntStateOf(0)
    internal var swallowed = false

    /**
     * The player has the screen, and needs the memory. What the pages show stays theirs, and the cache still finds it: they
     * are whole in the first moment they are seen again. All other pictures go.
     */
    fun leaveTo(player: PlatformContext) {
        if (Platform.current.weak) SingletonImageLoader.get(player).memoryCache?.trimToSize(0)
    }

    /** Things over the page that must not go dark: a menu, a question. */
    var over by mutableStateOf(0)

    internal val now: Plan get() = if (aside && plan != Plan.Dark) Plan.Aside else if (quiet && plan != Plan.Dark) Plan.Quiet else plan

    /** A page's own things are seen: not while a panel or the picture alone has the screen. */
    internal val pageShown: Boolean get() = !((aside || quiet) && plan != Plan.Dark)
}

/** Whether this is the page in front: two are there while one gives way to the other. */
val LocalInFront = compositionLocalOf { true }

/** Puts [card] behind this page, while it is the one in front. */
@Composable
fun Show(card: Card?, plan: Plan) {
    val front = LocalInFront.current
    LaunchedEffect(card, plan, front) {
        if (!front) return@LaunchedEffect
        Scene.plan = plan
        Scene.card = card
        if (plan == Plan.Dark) Start.ready = true
    }
}

/** After this long without a key only the picture and the title stay. */
private const val QUIET_MS = 12_000L

/** The lights go down when no key comes for a while ([watched]). By itself: only this is composed again at every key. */
@Composable
fun Watching() {
    LifecycleResumeEffect(Unit) {
        Scene.signs++
        onPauseOrDispose { Scene.quiet = false }
    }
    // (Without a picture there is nothing to be left alone with.)
    val may = Scene.card?.shot?.pictured == true && Scene.over == 0 && !Scene.aside && (Scene.plan == Plan.Home || Scene.plan == Plan.Film || Scene.plan == Plan.Series || Scene.plan == Plan.Live) && LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    LaunchedEffect(Scene.signs, may) {
        Scene.quiet = false
        if (!may) return@LaunchedEffect
        delay(QUIET_MS)
        Scene.quiet = true
    }
    if (Scene.quiet) MenuBackHandler { Scene.signs++ }
}

/** Sees every key first. One that turns the lights up again does nothing else. */
fun Modifier.watched(): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown) {
        Start.hurried = true
        Scene.presses++
        Scene.swallowed = Scene.quiet || (Scene.swallowed && !Start.over)
        Scene.signs++
    }
    Scene.swallowed
}

/** A page, which leaves the screen to the picture while something else has it. */
@Composable
fun Modifier.givesWay(): Modifier {
    val shown = Scene.pageShown
    val there by animateFloatAsState(if (shown) 1f else 0f, tween(if (Scene.quiet) 1_200 else if (shown) 250 else 160))
    return graphicsLayer {
        alpha = there * Start.arrival.value
        translationY = (1 - Start.arrival.value) * 16.dp.toPx()
    }
}

internal val Arrive = CubicBezierEasing(0f, 0f, 0f, 1f)
internal val Leave = CubicBezierEasing(0.4f, 0f, 1f, 1f)
private const val PICTURE_MS = 250

/** No picture is wanted for so long before the one that is there goes. */
private const val NOTHING_MS = 100L

/** For so long a title has been looked at before its still is fetched in full size, where that is a file of its own. */
private const val FINER_MS = 400L

/** The picture: 16 to 9, up in the right corner, as wide as the page but for its margin. */
private val PictureWidth = 896.dp
private val PictureHeight = 504.dp

/** Where people have their heads. */
private val UpperPart = BiasAlignment(0f, -0.56f)

private object Shades {
    private val Behind = Shade.Words(200f, 206f, 330f, 190f, 0.62f)
    private val Menu = 24f..120f
    private val home = Shade(left = 64f..190f, wash = 0.06f, washTo = 620f, bottom = 240f..480f, top = Menu)
    private val homeBright = Shade(left = 180f..660f, bottom = 240f..480f, top = Menu, words = Behind)
    private val film = Shade(left = 64f..190f, wash = 0.06f, washTo = 620f, bottom = 250f..504f, top = Menu)
    private val filmBright = Shade(left = 180f..660f, bottom = 250f..504f, top = Menu, words = Behind)
    private val series = Shade(left = 64f..190f, wash = 0.06f, washTo = 620f, bottom = 140f..350f, top = Menu)
    private val seriesBright = Shade(left = 180f..660f, bottom = 140f..350f, top = Menu, words = Behind)
    private val aside = Shade(right = 290f..470f, bottom = 210f..540f, bottomMost = 0.96f, top = null)
    private val quiet = Shade(bottom = 300f..560f, bottomMost = 0.92f, top = null)

    fun of(plan: Plan, bright: Boolean): Shade? = when (plan) {
        Plan.Dark -> null
        Plan.Home, Plan.Search, Plan.Live -> if (bright) homeBright else home
        Plan.Film -> if (bright) filmBright else film
        Plan.Series -> if (bright) seriesBright else series
        Plan.Aside -> aside
        Plan.Quiet -> quiet
    }

    /** In the order they are needed. */
    val all get() = listOf(home, homeBright, film, series, aside, filmBright, seriesBright, quiet)
}

@Composable
fun SceneLayer() {
    val plan = Scene.now
    val shade = Shades.of(plan, Scene.card?.shot?.bright == true)
    // The one that is needed first, the others when there is time.
    LaunchedEffect(shade) { withContext(Dispatchers.Default) { shade?.make() } }
    LaunchedEffect(Start.over) { if (Start.over) withContext(Dispatchers.Default) { Shades.all.forEach { it.make() } } }
    Box(
        Modifier.fillMaxSize().background(Stage.Room).graphicsLayer {
            scaleX = 1.08f - 0.08f * Start.arrival.value
            scaleY = scaleX
            alpha = if (Start.open) 1f else 0f
        },
    ) {
        Pictures(if (plan == Plan.Dark) Shot.None else Scene.card?.shot ?: Shot.None, plan)
        TitleWords(Scene.card.takeIf { plan != Plan.Dark }, plan)
    }
}

/** Where a picture stands. Read while drawing only: it changes in every frame when a panel opens. */
private class Place(private val open: State<Float>, private val aside: State<Float>, private val openTo: Float, private val asideTo: Float) {
    /** From 1 to 0: the page stands before it, and it makes room for the words. */
    val beside: Float get() = 1f - open.value
    val scale: Float get() = 1f + open.value * (960f / 896f - 1f)
    val left: Dp get() = aside.value.dp
    val moves: Boolean get() = open.value != openTo || aside.value != asideTo
}

/** The new picture comes up over the one before, once it is there. */
@Composable
private fun Pictures(wanted: Shot, plan: Plan) {
    val shots = remember { mutableStateListOf<Shot>() }
    val there = remember { mutableStateListOf<Shot>() }
    LaunchedEffect(wanted) {
        if (shots.lastOrNull()?.looksLike(wanted) == true) return@LaunchedEffect
        // (A page that opens has no card for a frame or two: the picture would go dark for a moment, and come back.)
        if (wanted === Shot.None && plan != Plan.Dark && shots.isNotEmpty()) delay(NOTHING_MS)
        // (One that never came up is not waited for. One that is up stays so when it is wanted again.)
        shots.removeAll { it !in there || it === wanted }
        shots += wanted
    }
    // Beside a panel the picture has all of the screen, with what is in it at the left.
    val openTo = if (plan == Plan.Aside || plan == Plan.Quiet) 1f else 0f
    val asideTo = if (plan == Plan.Aside) (232f - 960f * wanted.subject).coerceIn(-430f, 0f) else 0f
    val open = animateFloatAsState(openTo, spring(1f, 260f))
    val aside = animateFloatAsState(asideTo, spring(1f, 260f))
    val place = remember(openTo, asideTo) { Place(open, aside, openTo, asideTo) }
    shots.forEach { shot ->
        key(shot) {
            // (The same picture can come again, with more found in it.)
            var bright by remember { mutableStateOf(shot.bright) }
            if (shot.looksLike(wanted)) bright = wanted.bright
            OneShot(shot, Shades.of(plan, bright), place) {
                there += shot
                shots.removeAll { it !== shot && shots.indexOf(it) < shots.indexOf(shot) }
                there.removeAll { it !in shots }
            }
        }
    }
}

/** One at a time, and beside the posters: a row of them would stand before the still, or it before them. */
private val StillLane = ioDispatcher.limitedParallelism(1)

/**
 * A still as large as it is shown. Where that is a file of several megabytes, the next smaller one comes first, unless the
 * other is in memory already: a title is not to wait for it. [finerStill] takes its place.
 */
internal fun stillRequest(context: PlatformContext, source: String, density: Density): ImageRequest {
    val quick = quickStill(source)
    return still(context, if (quick == null || SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(source)) != null) source else quick, density)
}

/** What is to take the place of [first], the [stillRequest] of this [source]. Null: that is the best there is. */
private fun finerStill(context: PlatformContext, first: ImageRequest, source: String, density: Density): ImageRequest? =
    if (quickStill(source) == first.data) still(context, source, density) else null

/** The address of a still that is there sooner, a little too small for its place. Null: there is none that is known. */
internal fun quickStill(source: String): String? = fitted(source, 1280)

/** A thirtieth of the bytes: it stands there, soft, until the still itself has come. Null: that is in memory, or no small one is known. */
internal fun glanceRequest(context: PlatformContext, source: String): ImageRequest? =
    if (isInMemory(context, source)) null else smallOf(source)?.let { ImageRequest.Builder(context).data(it).crossfade(false).build() }

private fun still(context: PlatformContext, source: String, density: Density): ImageRequest = with(density) {
    // (It comes up with its shade, not by itself.)
    ImageRequest.Builder(context).data(imageModel(source)).size(PictureWidth.roundToPx(), PictureHeight.roundToPx()).scale(Scale.FILL).precision(Precision.INEXACT)
        .crossfade(false).decoderCoroutineContext(StillLane).build()
}

/**
 * A picture with its shade over it. Whatever moves on a page has all of the screen drawn again, and these two are the
 * largest things on it: so they are drawn into one picture of the size of the screen, and that is laid down in each frame.
 * Nothing in here may change while the page rests, or it would be made anew each time. While the picture itself moves it
 * is drawn as it is.
 */
@Composable
private fun OneShot(shot: Shot, shade: Shade?, place: Place, onThere: () -> Unit) {
    val up = remember { Animatable(0f) }
    var stands by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var comes by remember { mutableStateOf(false) }
    val show = { atOnce: Boolean ->
        if (shot !== Shot.None) Start.ready = true
        // (The small picture and the large one both say that they are there.)
        if (!comes) {
            comes = true
            scope.launch {
                up.animateTo(1f, tween(if (atOnce) 200 else PICTURE_MS, easing = Arrive))
                stands = true
                onThere()
            }
        }
        Unit
    }
    var failed by remember { mutableStateOf(false) }
    // The room alone: there is nothing to put a shade over, and one colour needs no picture.
    val bare = !shot.pictured && shot.glow == null
    val shading = rememberShading(shade)
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = up.value
            compositingStrategy = when {
                bare -> CompositingStrategy.ModulateAlpha
                // (Not before it is there, either: it would take the memory of a screen for nothing.)
                up.value == 0f || (up.value == 1f && (place.moves || shading.turns)) -> CompositingStrategy.Auto
                else -> CompositingStrategy.Offscreen
            }
        }.drawWithContent {
            drawRect(Stage.Room)
            drawContent()
            if (!bare) shading.drawOn(this)
        }.graphicsLayer {
            transformOrigin = TransformOrigin(1f, 0f)
            scaleX = place.scale
            scaleY = scaleX
            translationX = place.left.toPx()
        },
    ) {
        if (shot.channel != null) {
            LaunchedEffect(Unit) { show(false) }
            ChannelWindow(shot.channel, shot.poster)
        } else if (shot.source != null && !failed) {
            val context = LocalPlatformContext.current
            val still = Modifier.align(Alignment.TopEnd).size(PictureWidth, PictureHeight).graphicsLayer { translationX = (shot.shift * place.beside).dp.toPx() }
            var glance by remember { mutableStateOf(glanceRequest(context, shot.source)) }
            var glanced by remember { mutableStateOf(false) }
            glance?.let {
                AsyncImage(it, null, still, contentScale = ContentScale.Crop, alignment = UpperPart, onSuccess = {
                    glanced = true
                    show(false)
                })
            }
            // (Asked for a second time before it is there, it would be decoded twice.)
            var asks by remember { mutableStateOf(shot.coming?.isActive != true) }
            if (!asks) LaunchedEffect(Unit) {
                shot.coming?.join()
                asks = true
            } else Still(
                shot.source, still, stands,
                onThere = {
                    glance = null
                    show(false)
                },
                onFailed = { if (!glanced) failed = true },
            )
        } else {
            // No still: the sharp poster stands in the room, in the light of its own colour.
            LaunchedEffect(Unit) { if (shot.poster == null) show(true) }
            Canvas(Modifier.fillMaxSize()) {
                val glow = shot.glow ?: return@Canvas
                val middle = Offset(720.dp.toPx(), 180.dp.toPx())
                val across = 430.dp.toPx()
                scale(1f, 300f / 430f, middle) {
                    drawCircle(Brush.radialGradient(0f to glow.copy(alpha = 0.55f), 0.4f to glow.copy(alpha = 0.26f), 0.75f to glow.copy(alpha = 0.07f), 1f to glow.copy(alpha = 0f), center = middle, radius = across), across, middle)
                }
            }
            if (shot.poster != null) AsyncImage(
                imageModel(shot.poster), null, Modifier.offset(650.dp, 72.dp).size(148.dp, 222.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Crop, onSuccess = { show(false) }, onError = { show(true) },
            )
        }
    }
}

/** The still itself. [stands]: it has come up, and if it is the small one the large one is fetched now. */
@Composable
private fun Still(source: String, modifier: Modifier, stands: Boolean, onThere: () -> Unit, onFailed: () -> Unit) {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    val first = remember { stillRequest(context, source, density) }
    val finer = remember { finerStill(context, first, source, density) }
    var looked by remember { mutableStateOf(false) }
    var fine by remember { mutableStateOf(false) }
    // There is no small one after all: it is up to the large one.
    var alone by remember { mutableStateOf(false) }
    if (!fine && !alone) AsyncImage(first, null, modifier, contentScale = ContentScale.Crop, alignment = UpperPart, onSuccess = { onThere() }, onError = { if (finer == null) onFailed() else alone = true })
    if (finer == null) return
    if (stands) LaunchedEffect(Unit) {
        // (Not for one that is only passed.)
        delay(FINER_MS)
        looked = true
    }
    // Over the small one, which goes once this one is there.
    if (looked || alone) AsyncImage(finer, null, modifier, contentScale = ContentScale.Crop, alignment = UpperPart, onSuccess = { if (alone) onThere() else fine = true }, onError = { if (alone) onFailed() })
}

/** The shade over a picture. On another page the one turns into the other. */
private class Shading(first: Shade?) {
    private var before by mutableStateOf<Shade?>(null)
    private var now by mutableStateOf(first)
    private val turn = Animatable(1f)
    val turns: Boolean get() = before != null

    suspend fun turnTo(wanted: Shade?) {
        if (wanted === now) return
        before = now
        now = wanted
        turn.snapTo(0f)
        turn.animateTo(1f, tween(PICTURE_MS, easing = LinearEasing))
        before = null
    }

    fun drawOn(scope: DrawScope) {
        before?.drawOn(scope, 1f - turn.value)
        now?.drawOn(scope, if (before == null) 1f else turn.value)
    }
}

/** Where there is no picture none is wanted: the one that goes keeps its last. */
@Composable
private fun rememberShading(wanted: Shade?): Shading {
    var last by remember { mutableStateOf(wanted) }
    if (wanted != null) last = wanted
    val shading = remember { Shading(last) }
    LaunchedEffect(last) { shading.turnTo(last) }
    return shading
}

/** The title, in its own lettering or in ours, and what there is to say of it. */
@Composable
private fun TitleWords(card: Card?, plan: Plan) {
    val low by animateFloatAsState(plan.name_.value, if (plan == Plan.Quiet) tween(1200) else spring(1f, 260f))
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = (low - Plan.Home.name_.value).dp.toPx() }) {
        val small = plan == Plan.Search || plan == Plan.Series
        Swap(card, same = { a, b -> a.front.name == b.front.name && a.lettering?.source == b.lettering?.source }, Modifier.padding(start = TvSide).height(Plan.Home.name_).width(520.dp), Alignment.BottomStart) {
            if (it.front.onAir) ChannelTitle(channelName(it.front.name).name) else TitleName(it.front.name, it.lettering, most = if (plan == Plan.Search) 80.dp else if (small) 92.dp else 96.dp)
        }
        val said = card?.front?.takeIf { plan.facts }?.let { Said(it, plan.text, if (plan == Plan.Film) 3 else 2, if (plan == Plan.Home) 352.dp else 336.dp) }
        Swap(said, same = { _, _ -> false }, Modifier.padding(start = TvSide, top = Plan.Home.name_ + 16.dp), Alignment.TopStart) { FactsAndText(it) }
    }
}

/** A channel has the window to itself: its logo in it, or its letters. */
@Composable
private fun ChannelWindow(name: String, logo: String?) {
    val measurer = rememberTextMeasurer()
    val looked = rememberLettering(logo)
    val lettering = looked.lettering
    val letters = remember(name) { channelLetters(name) }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            windowLight(Offset(712.dp.toPx(), 192.dp.toPx()), 330.dp.toPx(), 250.dp.toPx())
            translate(586.dp.toPx(), 44.dp.toPx()) { windowPane(6.2f.dp.toPx()) }
            if (lettering == null && looked.done) {
                val size = if (letters.length > 2) 136 else if (fromRight(letters)) 124 else 204
                val print = measurer.measure(letters, posterFor(letters, poster(size, size, 800)).copy(color = Stage.Room), softWrap = false)
                val foot = if (size == 204) 266.dp.toPx() else 193.dp.toPx() + print.firstBaseline * 0.36f
                drawText(print, topLeft = Offset(704.dp.toPx() - print.size.width / 2, foot - print.firstBaseline))
            }
        }
        // (In one colour: whatever a channel draws its logo in, it has to be read on lamplight.)
        if (lettering != null) Box(Modifier.offset(624.dp, 133.dp).size(160.dp, 120.dp), contentAlignment = Alignment.Center) {
            LetteringPicture(lettering, name, 8_600f, 150.dp, 96.dp, if (lettering.solid) Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) else Modifier, tint = Stage.Room.takeIf { lettering.plain })
        }
    }
}

/** What stands under the title. */
internal data class Said(val front: Front, val text: Boolean, val lines: Int, val width: Dp)

/** What was there goes, then what is new comes up a little. [same]: only its details differ, and it stays. */
@Composable
internal fun <T : Any> Swap(wanted: T?, same: (T, T) -> Boolean, modifier: Modifier, alignment: Alignment, content: @Composable (T) -> Unit) {
    var shown by remember { mutableStateOf(wanted) }
    val here = remember { Animatable(if (wanted == null) 0f else 1f) }
    LaunchedEffect(wanted) {
        val now = shown
        if (now == wanted) {
            if (wanted != null) here.animateTo(1f, tween(120))
            return@LaunchedEffect
        }
        if (now != null && wanted != null && same(now, wanted)) {
            shown = wanted
            here.animateTo(1f, tween(120))
            return@LaunchedEffect
        }
        if (now != null) here.animateTo(0f, tween((90 * here.value).toInt(), easing = LinearEasing))
        shown = wanted
        if (wanted != null) here.animateTo(1f, tween(220, easing = Arrive))
    }
    Box(
        modifier.graphicsLayer {
            alpha = here.value
            translationY = (1 - here.value) * 8.dp.toPx()
        },
        contentAlignment = alignment,
    ) { shown?.let { content(it) } }
}
