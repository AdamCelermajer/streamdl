package dev.streamdl.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.LiveTv
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.icons.MusicNote
import dev.streamdl.app.ui.icons.Radio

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
    kind: String, source: String?, name: String, shape: PosterShape, modifier: Modifier = Modifier, showTitle: Boolean = true, onFailed: () -> Unit = {},
) {
    when {
        !Kinds.hasLogo(kind) -> Artwork(source, name, modifier, showTitle, onFailed = onFailed)
        Kinds.isForListening(kind) && !Kinds.isOnAir(kind) -> Artwork(source, name, modifier, showTitle, contentScale = ContentScale.Fit, onFailed = onFailed)
        // No shape was named: it can be any logo, and gets some room around it.
        else -> Artwork(
            source, name, modifier, showTitle, contentScale = ContentScale.Fit, onFailed = onFailed,
            imagePadding = if (shape == PosterShape.POSTER) 10.dp else 0.dp, tile = LogoTile,
        )
    }
}

/**
 * The wide picture on top of a page: the backdrop, else the poster cut to fill it. A logo
 * ([logo]: also for a station its addon calls a movie) stands whole in the free part, above
 * the name that is written over the lower end.
 */
@Composable
fun WidePicture(kind: String, background: String?, poster: String?, name: String, modifier: Modifier = Modifier, logo: Boolean = Kinds.hasLogo(kind)) {
    if (!background.isNullOrBlank() || !logo) {
        Artwork(background?.takeIf { it.isNotBlank() } ?: poster, name, modifier, showTitle = false, mark = true)
    } else {
        Box(modifier.background(LogoTile)) {
            Artwork(
                poster, name, Modifier.matchParentSize().padding(start = 56.dp, end = 56.dp, top = 40.dp, bottom = 88.dp),
                showTitle = false, contentScale = ContentScale.Fit, tile = SolidColor(Color.Transparent),
            )
        }
    }
}
