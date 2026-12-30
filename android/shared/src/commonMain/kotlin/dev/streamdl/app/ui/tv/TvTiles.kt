package dev.streamdl.app.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.Cover
import dev.streamdl.app.ui.common.LocalConnections
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.isInMemory
import dev.streamdl.app.ui.common.pictureFor
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.common.rememberCover
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.episodes.NewMark
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.lampEdge
import dev.streamdl.app.ui.theme.lampOf
import dev.streamdl.app.ui.theme.poster
import dev.streamdl.app.ui.theme.posterFor
import dev.streamdl.app.ui.theme.pressOf
import kotlin.math.roundToInt

val PosterWidth = 112.dp
val WideWidth = 224.dp
val ChannelWidth = 152.dp
val ChannelHeight = 86.dp
val TileGap = 20.dp
internal val CardCorner = 8.dp

/** Pressed: [onClick]; held: [menu]. */
fun Modifier.pressed(touches: MutableInteractionSource, menu: RowMenu?, label: String? = null, onClick: () -> Unit): Modifier = combinedClickable(
    interactionSource = touches, indication = null, role = Role.Button, onClickLabel = label,
    onLongClickLabel = if (menu?.hasActions == true) "More" else null, onLongClick = if (menu?.hasActions == true) ({ menu.show() }) else null, onClick = onClick,
)

/**
 * A picture the remote can be on: then it is a little larger, with a lit edge and light under it. Only the picture grows:
 * words beside it would shimmer. [named]: its name stands right below. [cover]: of a picture that hides the card.
 */
@Composable
internal fun LitPicture(
    touches: MutableInteractionSource, menu: RowMenu?, onClick: () -> Unit, modifier: Modifier, grows: Float = 0.06f, named: Boolean = false, whole: () -> Boolean = { false },
    cover: Cover? = null, content: @Composable BoxScope.(State<Float>) -> Unit,
) {
    val on = touches.hasRemote()
    val lamp = lampOf(on, atOnce = false)
    val held by touches.collectIsPressedAsState()
    val press = pressOf(held)
    Box(modifier.pressed(touches, menu, onClick = onClick)) {
        Box(
            Modifier.matchParentSize().graphicsLayer {
                scaleX = 1f + grows * lamp.value - 0.03f * press.value
                scaleY = scaleX
            }.lampEdge(lamp, CardCorner, named, whole),
        ) { Box(Modifier.matchParentSize().clip(RoundedCornerShape(CardCorner)).drawBehind { if (cover?.showsGround() != false) drawRect(Stage.Card, alpha = if (whole()) (1f - lamp.value).coerceIn(0f, 1f) else 1f) }) { content(lamp) } }
        menu?.let { RowMenuPopup(it) }
    }
}

/** How much of it was seen. */
@Composable
internal fun BoxScope.SeenLine(part: Float, start: Dp = 12.dp, end: Dp = 12.dp, bottom: Dp = 10.dp) = Box(
    Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = start, end = end, bottom = bottom).height(3.dp).drawBehind {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(Stage.Paper, alpha = 0.32f, cornerRadius = round)
        drawRoundRect(Stage.Lamp, size = Size(size.width * part.coerceIn(0.02f, 1f), size.height), cornerRadius = round)
    },
)

private val FootShade = Brush.verticalGradient(0f to Stage.Room.copy(alpha = 0f), 0.35f to Stage.Room.copy(alpha = 0.28f), 0.7f to Stage.Room.copy(alpha = 0.76f), 1f to Stage.Room.copy(alpha = 0.92f))

/** The dark foot of a picture that something is written on. */
@Composable
internal fun BoxScope.Foot(height: Dp) = Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(height).background(FootShade))

internal fun tileWidth(drawn: PosterShape, poster: Dp): Dp = when (drawn) {
    PosterShape.LANDSCAPE -> WideWidth
    PosterShape.SQUARE -> ChannelWidth
    PosterShape.POSTER -> poster
}

/** The poster that the tile of [item] in a row will ask for. Null: it has none, or the poster is there. */
internal fun posterOf(item: MetaPreview, context: PlatformContext, density: Density): ImageRequest? {
    if (Kinds.hasLogo(item.kind) || item.showsAsText()) return null
    val source = item.poster ?: return null
    val width = with(density) { tileWidth(item.posterShape, PosterWidth).roundToPx() }
    return if (isInMemory(context, source, width)) null else pictureFor(context, source, width, (width / item.posterShape.ratio()).roundToInt())
}

/** A title in a row or a grid: its poster alone. What it is called, and more, stands behind the page. */
@Composable
fun TvTile(
    front: Front, shape: PosterShape, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = null,
    progress: Float = 0f, fresh: Int = 0, asText: Boolean = false, menu: RowMenu? = null, watched: Boolean = false,
    /** Those beside it in its row ([spotlit]). */
    near: () -> List<Front> = { emptyList() },
    /** It is half seen through where it stands ([Cover]). */
    dimmed: () -> Boolean = { false },
) {
    if (front.onAir && !Kinds.isForListening(front.kind)) return ChannelTile(front, onClick, modifier, width != null, menu)
    val touches = remember { MutableInteractionSource() }
    val drawn = Kinds.shape(front.kind, shape)
    var failed by remember(front.poster, LocalConnections.current) { mutableStateOf(false) }
    val printed = asText || failed || front.poster.isNullOrBlank()
    val cover = rememberCover(front.poster, dimmed)
    val across = if (width == null) Modifier.fillMaxWidth() else Modifier.width(tileWidth(drawn, width))
    LitPicture(touches, menu, onClick, modifier.spotlit(front, near).then(across).aspectRatio(drawn.ratio()), grows = if (drawn == PosterShape.LANDSCAPE) 0.06f else 0.08f, cover = cover.takeUnless { printed }) {
        if (printed) PrintedPoster(front.name)
        else TitlePicture(front.kind, front.poster, front.name, shape, Modifier.fillMaxSize(), showTitle = false, cover = cover, onFailed = { failed = true })
        // (One mark at the foot, never two.)
        if (progress > 0f) {
            Foot(46.dp)
            SeenLine(progress, 9.dp, 9.dp, 9.dp)
        } else if (watched) {
            Foot(46.dp)
            Icon(House.check, "Watched", Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 7.dp).size(20.dp), tint = Stage.Lamp)
        }
        NewMark(fresh, Modifier.align(Alignment.TopEnd))
    }
}

/** What was begun: the picture of where it was left, with the title's lettering on it. [starting]: OK was pressed, and the player is not there yet. */
@Composable
internal fun GoingTile(
    front: Front, picture: String?, progress: Float, fresh: Int, menu: RowMenu?, onClick: () -> Unit, modifier: Modifier = Modifier, near: () -> List<Front> = { emptyList() }, dimmed: () -> Boolean = { false },
    starting: () -> Boolean = { false },
) {
    val touches = remember { MutableInteractionSource() }
    val sources = remember(front, picture) { listOfNotNull(picture, front.still, front.poster).distinct() }
    var at by remember(sources, LocalConnections.current) { mutableStateOf(0) }
    val lettering = rememberLettering(front.logo)
    val source = sources.getOrNull(at)
    val cover = rememberCover(source, dimmed)
    LitPicture(touches, menu, onClick, modifier.spotlit(front, near).size(WideWidth, 126.dp), cover = cover) {
        if (source != null) AsyncImage(
            imageModel(source), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            onLoading = { cover.follow(it) }, onSuccess = { cover.follow(it) },
            onError = {
                cover.follow(it)
                at++
            },
        )
        Foot(98.dp)
        if (lettering.lettering != null) LetteringPicture(lettering.lettering, front.name, 3_400f, 124.dp, 46.dp, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 23.dp))
        else if (lettering.done) Text(
            front.name.uppercase(), Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 20.dp).widthIn(max = 180.dp),
            style = posterFor(front.name, poster(26, 23)), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (progress > 0f) SeenLine(progress)
        NewMark(fresh, Modifier.align(Alignment.TopEnd))
        if (starting()) Box(Modifier.matchParentSize().background(Stage.Ink.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(30.dp).semantics { contentDescription = "Loading" }, color = Stage.Paper, strokeWidth = 3.dp)
        }
    }
}

/** A channel: its logo, or its letters; its name below, because not every logo says it. */
@Composable
internal fun ChannelTile(front: Front, onClick: () -> Unit, modifier: Modifier = Modifier, inRow: Boolean = true, menu: RowMenu? = null) {
    val touches = remember { MutableInteractionSource() }
    var failed by remember(front.poster, LocalConnections.current) { mutableStateOf(false) }
    val name = remember(front.name) { channelName(front.name) }
    Column(if (inRow) Modifier.width(ChannelWidth) else Modifier) {
        val logo = rememberLettering(front.poster)
        LitPicture(touches, menu, onClick, modifier.spotlit(front).fillMaxWidth().height(ChannelHeight), named = true, whole = { failed || logo.lettering == null }) { lamp ->
            if (logo.lettering != null && !failed) ChannelLogo(logo.lettering, name.name) { failed = true }
            else if (failed || logo.done) ChannelLetters(name.name, { lamp.value })
        }
        Text(name.name, Modifier.fillMaxWidth().padding(top = 11.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val LogoGround = Brush.verticalGradient(listOf(Color(0xFF24201D), Color(0xFF1B1816)))

/** A channel's logo in the middle of its tile. One that comes on a ground of its own gives it to the whole tile. */
@Composable
private fun BoxScope.ChannelLogo(logo: Lettering, name: String, onFailed: () -> Unit) {
    Box(Modifier.matchParentSize().then(if (logo.ground != null) Modifier.background(logo.ground) else Modifier.background(LogoGround)))
    if (logo.solid) AsyncImage(imageModel(logo.source), name, Modifier.matchParentSize(), contentScale = if (logo.ground != null) ContentScale.Fit else ContentScale.Crop, onError = { onFailed() })
    else LetteringPicture(logo, name, 3_600f, 112.dp, 44.dp, Modifier.align(Alignment.Center), onFailed = onFailed)
}

/** The last of a row that has more: as high as what is in it. */
@Composable
fun TvMore(label: String, shape: PosterShape, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val touches = remember { MutableInteractionSource() }
    val size = when (shape) {
        PosterShape.LANDSCAPE -> Modifier.size(ChannelWidth, ChannelHeight)
        PosterShape.SQUARE -> Modifier.size(PosterWidth, ChannelWidth)
        PosterShape.POSTER -> Modifier.size(PosterWidth, PosterWidth * 1.5f)
    }
    val on = touches.hasRemote()
    LitPicture(touches, null, onClick, modifier.then(size), grows = 0.06f, whole = { true }) {
        Text(label, Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelLarge, color = if (on) Stage.Ink else Stage.Mid, maxLines = 1)
    }
}

