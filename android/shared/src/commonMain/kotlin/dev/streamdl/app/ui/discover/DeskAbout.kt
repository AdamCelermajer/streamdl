package dev.streamdl.app.ui.discover

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.TitlePicture
import dev.streamdl.app.ui.common.formatSpan
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.Fade
import dev.streamdl.app.ui.desk.FilmArt
import dev.streamdl.app.ui.desk.LocalGround
import dev.streamdl.app.ui.desk.WordButton
import dev.streamdl.app.ui.desk.WordGap
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette

// What a computer's page says of a title it shows large: at the top of Home and beside the posters of Discover.

/** Its art, which gives the page its colour ([FilmArt]). Another one comes softly. Null: the page is plain. */
@Composable
internal fun TitleArt(art: String?, fade: Fade, alignment: Alignment, modifier: Modifier, onFailed: () -> Unit = {}) {
    val ground = LocalGround.current
    LaunchedEffect(art) { if (art == null) ground.plain() }
    Crossfade(art, modifier, tween(180)) { if (it != null) FilmArt(it, fade, alignment, Modifier.fillMaxSize(), tones = it == art, onFailed = onFailed) }
}

/** In place of the art: a channel has nothing but its logo. */
@Composable
internal fun LogoPicture(item: MetaPreview, modifier: Modifier) = Box(modifier, contentAlignment = Alignment.Center) {
    TitlePicture(
        item.kind, item.poster ?: item.logo, item.name, item.posterShape,
        Modifier.width(240.dp).aspectRatio(Kinds.shape(item.kind, item.posterShape).ratio()).clip(PictureShape).clearAndSetSemantics { }, showTitle = false,
    )
}

/** Its own lettering, no larger than [width] x [height], or its name in letters of [size]. [meanwhile]: the name is there until the lettering is. */
@Composable
internal fun TitleName(logo: String?, name: String, width: Dp, height: Dp, size: Int, meanwhile: Boolean, modifier: Modifier = Modifier) {
    var shown by remember(logo) { mutableStateOf(false) }
    var failed by remember(logo) { mutableStateOf(logo.isNullOrBlank()) }
    Box(modifier.heightIn(min = if (failed && !meanwhile) 0.dp else height), contentAlignment = Alignment.BottomStart) {
        if (failed || meanwhile && !shown) {
            val letters = if (name.length > LONG) size * 2 / 3 else size
            Text(
                name, style = DeskText.Name.copy(fontSize = letters.sp, lineHeight = (letters * 0.885f).sp), color = Palette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (!failed) AsyncImage(
            imageModel(logo), contentDescription = name, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, modifier = Modifier.width(width).height(height),
            onSuccess = { shown = true }, onError = { failed = true },
        )
    }
}

private const val LONG = 32

/** Its year, how long it is and the like, beside each other. */
@Composable
internal fun FactsLine(facts: List<String?>, size: Int, gap: Dp, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(gap), maxLines = 2) {
        facts.forEach {
            if (!it.isNullOrBlank()) Text(it, style = DeskText.Body.copy(fontSize = size.sp, fontWeight = FontWeight.Medium), color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val Minutes = Regex("""(\d+)\s*min\.?""")

/** "113 min", as most addons say it, in hours; anything else as it is. */
internal fun runtimeText(runtime: String?): String? {
    val minutes = Minutes.matchEntire(runtime?.trim() ?: return null)?.groupValues?.get(1)?.toLongOrNull() ?: return runtime
    return if (minutes % 60 == 0L && minutes > 0) "${minutes / 60}\u00A0h" else formatSpan(minutes * 60)
}

/** The one thing to do with it, and beside that the library. [inLibrary] null: not known yet. */
@Composable
internal fun WatchAndLibrary(
    kind: String, inLibrary: Boolean?, busy: Boolean, onOpen: () -> Unit, onLibrary: () -> Unit, modifier: Modifier = Modifier, watch: Modifier = Modifier, more: @Composable () -> Unit = {},
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(WordGap), verticalAlignment = Alignment.CenterVertically) {
        DeskButton(if (Kinds.isSoundOnly(kind)) "Listen" else "Watch", watch, icon = Ph.Play, main = true, onClick = onOpen)
        WordButton(
            if (inLibrary == true) "In library" else "Library", if (inLibrary == true) Ph.Check else Ph.Add,
            Modifier.semantics { if (inLibrary != null) stateDescription = if (inLibrary) "In your library" else "Not in your library" }, busy = busy, onClick = onLibrary,
        )
        more()
    }
}
