package dev.streamdl.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.LiveTv
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.MusicNote
import dev.streamdl.app.ui.icons.Radio
import dev.streamdl.app.ui.theme.Palette
import kotlinx.coroutines.delay

// Pictures of channels and stations: logos, most of them wide and with nothing behind them.
// A film poster fills its cell; a logo is shown whole.

/** Behind a logo with a transparent background: channels draw them in white as well as in black. */
val LogoTile: Brush = Brush.linearGradient(listOf(Color(0xFF6B6259), Color(0xFF575048)))

fun kindIcon(kind: String): ImageVector = when {
    Kinds.isSoundOnly(kind) && Kinds.isOnAir(kind) -> Icons.Rounded.Radio
    Kinds.isForListening(kind) -> Icons.Rounded.MusicNote
    Kinds.isOnAir(kind) || Kinds.isChannel(kind) -> Icons.Rounded.LiveTv
    else -> Icons.Rounded.Movie
}

/** A title's picture in its cell ([Kinds.shape]): a poster cut to fill it, a logo or a cover whole. */
@Composable
fun TitlePicture(
    kind: String, source: String?, name: String, shape: PosterShape, modifier: Modifier = Modifier, showTitle: Boolean = true,
    /** Of a poster only: around the others the ground is seen. */
    cover: Cover? = null,
    onFailed: () -> Unit = {},
) {
    when {
        !Kinds.hasLogo(kind) -> Artwork(source, name, modifier, showTitle, cover = cover, onFailed = onFailed)
        Kinds.isForListening(kind) && !Kinds.isOnAir(kind) -> Artwork(source, name, modifier, showTitle, contentScale = ContentScale.Fit, onFailed = onFailed)
        // No shape was named: it can be any logo, and gets some room around it.
        else -> Artwork(
            source, name, modifier, showTitle, contentScale = ContentScale.Fit, onFailed = onFailed,
            imagePadding = if (shape == PosterShape.POSTER) 10.dp else 0.dp, tile = LogoTile,
        )
    }
}

/** Longer than a picture takes to fade in. */
internal const val COVERED_MS = 400L

internal fun softRequest(context: PlatformContext, source: String): ImageRequest =
    ImageRequest.Builder(context).data(imageModel(source)).size(16, 24).precision(Precision.EXACT).crossfade(false)
        // Under a name of its own: it must not take the place of the full poster in memory.
        .memoryCacheKey("soft|$source").build()

/** [source] as a few soft patches of its colours: decoded tiny and drawn large, which costs next to nothing. */
@Composable
private fun SoftPicture(source: String, modifier: Modifier = Modifier, keep: Alignment = Alignment.Center) {
    val context = LocalPlatformContext.current
    AsyncImage(remember(source) { softRequest(context, source) }, contentDescription = null, contentScale = ContentScale.Crop, alignment = keep, alpha = 0.7f, modifier = modifier)
}

/**
 * The wide picture on top of a page: the backdrop, else the poster cut to fill it. A logo
 * ([logo]: also for a station its addon calls a movie) stands whole in the free part, above
 * the name that is written over the lower end.
 */
@Composable
fun WidePicture(
    kind: String, background: String?, poster: String?, name: String, modifier: Modifier = Modifier, logo: Boolean = Kinds.hasLogo(kind),
    /** Until the picture is there, the poster shines through softly. For a poster that was on the screen just now. */
    soft: Boolean = false,
    /** A backdrop may still come: the poster does not take its place yet. */
    waiting: Boolean = false,
    keep: Alignment = Alignment.Center,
    onFailed: () -> Unit = {},
) {
    if (soft && !logo && !poster.isNullOrBlank()) {
        val picture = background?.takeIf { it.isNotBlank() } ?: poster.takeIf { !waiting }
        var shown by remember(picture) { mutableStateOf(false) }
        val context = LocalPlatformContext.current
        var covered by remember(picture) { mutableStateOf(picture != null && isInMemory(context, picture)) }
        // (The soft one goes when the picture over it has faded in, not before.)
        if (shown) LaunchedEffect(picture) {
            delay(COVERED_MS)
            covered = true
        }
        Box(modifier.background(Palette.Slate)) {
            // (The first one stays: the addon may name another poster than the row did.)
            val under = remember { poster }
            if (!covered) SoftPicture(under, Modifier.matchParentSize(), keep)
            if (picture != null) Artwork(
                picture, name, Modifier.matchParentSize(), showTitle = false, tile = SolidColor(Color.Transparent),
                large = true, keep = keep, onShown = { shown = true }, onFailed = onFailed,
            )
        }
    } else if (!background.isNullOrBlank() || !logo) {
        Artwork(background?.takeIf { it.isNotBlank() } ?: poster, name, modifier, showTitle = false, mark = true, large = true, keep = keep)
    } else {
        Box(modifier.background(LogoTile)) {
            Artwork(
                poster, name, Modifier.matchParentSize().padding(start = 56.dp, end = 56.dp, top = 40.dp, bottom = 88.dp),
                showTitle = false, contentScale = ContentScale.Fit, tile = SolidColor(Color.Transparent),
            )
        }
    }
}

/** Where people have their heads. */
private val UpperPart = BiasAlignment(0f, -0.6f)

/**
 * A [WidePicture] for the right side of something wide, nearly whole. It runs out to [ground] at the left, where the words
 * are, and with [foot] at its lower end. Over the full width of a television only a strip of it would be left.
 */
@Composable
fun SidePicture(
    kind: String, background: String?, poster: String?, name: String, modifier: Modifier = Modifier, logo: Boolean = Kinds.hasLogo(kind),
    soft: Boolean = false, waiting: Boolean = false, ground: Color = Palette.Ink, foot: Boolean = false, onFailed: () -> Unit = {},
) {
    if (background.isNullOrBlank() && poster.isNullOrBlank()) return
    Box(modifier) {
        WidePicture(kind, background, poster, name, Modifier.matchParentSize(), logo, soft, waiting, UpperPart, onFailed)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to ground, 0.15f to ground.copy(alpha = 0.85f), 0.6f to Color.Transparent)))
        if (foot) Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to ground)))
    }
}
