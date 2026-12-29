package dev.streamdl.app.ui.common

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.streamdl.app.ui.desk.DeskButton
import dev.streamdl.app.ui.desk.rememberPartLight
import dev.streamdl.app.ui.desk.lightsUp
import dev.streamdl.app.ui.desk.PartLight
import dev.streamdl.app.ui.desk.LocalDesk
import dev.streamdl.app.ui.desk.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.platform.isPath
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.CloudOff
import dev.streamdl.app.ui.icons.House
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Movie
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.tv.BarHeight
import dev.streamdl.app.ui.tv.Front
import dev.streamdl.app.ui.tv.MessagePage
import dev.streamdl.app.ui.tv.PosterWidth
import dev.streamdl.app.ui.tv.PrintedGround
import dev.streamdl.app.ui.tv.TvTile
import dev.streamdl.app.ui.tv.front

/** A remote URL or an absolute local path, as Coil wants it. */
fun imageModel(source: String?): Any? = when {
    source.isNullOrBlank() -> null
    isPath(source) -> localImageModel(source)
    else -> source
}

fun PosterShape.ratio(): Float = when (this) {
    PosterShape.POSTER -> 2f / 3f
    PosterShape.LANDSCAPE -> 16f / 9f
    PosterShape.SQUARE -> 1f
}

/** Counts how often the connection came back: a picture that failed before is asked for again. */
val LocalConnections = compositionLocalOf { 0 }

private val PlaceholderBrush by lazy { Brush.linearGradient(listOf(Palette.SlateHigh, Palette.Slate)) }

/**
 * An image over a tinted placeholder that shows the title while (or if) there is no picture.
 * [contentScale]: posters fill the cell (Crop); a logo is shown whole (Fit), with [imagePadding].
 */
@Composable
fun Artwork(
    source: String?,
    title: String,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
    contentScale: ContentScale = ContentScale.Crop,
    /** What stays of a picture that is cut. */
    keep: Alignment = Alignment.Center,
    imagePadding: Dp = 0.dp,
    tile: Brush = PlaceholderBrush,
    /** Without a title: something quiet to look at when there is no picture. For large ones. */
    mark: Boolean = false,
    /** A large one: a small one of it stands in until it is there. */
    large: Boolean = false,
    /** Learns whether the picture hides the [tile], which is not painted then. Not for a [large] one, nor for one that leaves some of its cell free. */
    cover: Cover? = null,
    onShown: () -> Unit = {},
    onFailed: () -> Unit = {},
    /** Lies over the picture. */
    over: @Composable BoxScope.() -> Unit = {},
) {
    val model = imageModel(source)
    // Once the picture covers the cell, the title under it is not laid out or drawn any more.
    var loaded by remember(model) { mutableStateOf(false) }
    val connections = LocalConnections.current
    var failed by remember(model, connections) { mutableStateOf(false) }
    Box(
        if (cover == null) modifier.background(tile) else modifier.drawBehind { if (cover.showsGround()) drawRect(tile) },
        contentAlignment = Alignment.Center,
    ) {
        if (showTitle && !loaded) {
            // No picture will come: the title is all there is, so it is shown to be read.
            val missing = model == null || failed
            Text(
                if (missing) tileText(title) else title,
                style = MaterialTheme.typography.labelMedium,
                color = if (missing) Palette.TextDim else Palette.TextFaint,
                textAlign = TextAlign.Center,
                maxLines = if (missing) 5 else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp),
            )
        }
        if (mark && (model == null || failed)) if (onTv) PrintedGround(title, Modifier.fillMaxSize()) else NoPicture(Modifier.fillMaxSize())
        if (model != null && !failed) {
            val context = LocalPlatformContext.current
            val small = remember(model) { source?.takeIf { large && !isInMemory(context, it) }?.let(::smallOf) }
            var first by remember(model) { mutableStateOf(small != null) }
            if (first && source != null) LaunchedEffect(model) { if (isOnDevice(context, source)) first = false }
            AsyncImage(
                model = when {
                    first -> small
                    small != null -> remember(model) { ImageRequest.Builder(context).data(model).placeholderMemoryCacheKey(small).crossfade(200).build() }
                    // (The same one that is in memory for a smaller place.)
                    large -> remember(model) { ImageRequest.Builder(context).data(model).placeholderMemoryCacheKey(source).build() }
                    else -> model
                },
                contentDescription = title,
                contentScale = contentScale,
                alignment = keep,
                modifier = Modifier.fillMaxSize().padding(imagePadding),
                onLoading = { cover?.follow(it) },
                onSuccess = {
                    cover?.follow(it)
                    first = false
                    loaded = true
                    onShown()
                },
                onError = {
                    cover?.follow(it)
                    if (first) {
                        first = false
                    } else {
                        failed = true
                        onFailed()
                    }
                },
            )
        }
        over()
    }
}

/**
 * The picture of an episode. Many have none, above all before they are out: then the show's own,
 * [instead], takes its place, darker and with the episode's [number] on it. [title]: what it is of.
 * [onNothing]: there is no picture at all.
 */
@Composable
fun EpisodeArtwork(
    picture: String?, instead: String?, title: String, modifier: Modifier = Modifier, number: String? = null, showTitle: Boolean = true, onNothing: () -> Unit = {},
) {
    var missing by remember(picture, LocalConnections.current) { mutableStateOf(imageModel(picture) == null) }
    val quiet = !showTitle || number != null
    // The same parts with and without a picture of its own: in a list they are used again for another row.
    Artwork(
        if (missing) instead else picture, title, modifier, showTitle = !quiet, mark = quiet,
        onFailed = {
            val nothing = missing || imageModel(instead) == null
            missing = true
            if (nothing) onNothing()
        },
    ) {
        if (missing && !number.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().background(Palette.Ink.copy(alpha = 0.4f)))
            Text(
                "E$number", style = MaterialTheme.typography.labelSmall, color = Palette.Text, maxLines = 1,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Palette.Ink.copy(alpha = 0.8f)).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/**
 * A tile for something that has no poster of its own: a file of the user's own, a
 * title an addon lists by name only, a poster that could not be loaded. The name is the content, so
 * it is set large enough to read and wraps; a picture, if there is one, stays behind it as a dim
 * backdrop. [icon]: for what is not a film.
 */
@Composable
fun TextTile(name: String, modifier: Modifier = Modifier, backdrop: String? = null, icon: ImageVector? = null) {
    val model = imageModel(backdrop)
    Box(modifier.background(PlaceholderBrush).border(1.dp, Palette.Line, MaterialTheme.shapes.small)) {
        if (model != null) {
            AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, alpha = 0.18f, modifier = Modifier.fillMaxSize())
        }
        if (icon != null) Icon(icon, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.padding(10.dp).size(18.dp))
        // The ellipsis falls on the last line that fits.
        Text(
            tileText(name),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = Palette.Text,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, top = if (icon != null) 34.dp else 10.dp, bottom = 10.dp).semantics { contentDescription = name },
        )
    }
}

private val ReleaseWords = Regex("""(?i)(\b(2160|1080|720|480)p\b|\bx26[45]\b|\bh\.?26[45]\b|\bweb-?(dl|rip)\b|\bblu-?ray\b|\.(mkv|mp4|avi|m4v|webm|iso|zip|rar)$)""")

/**
 * True for what is shown as a [TextTile]: no poster, or a file rather than a title (Stremio
 * type "other" with a release-style name, as in a list of files). Such a "poster"
 * is at best a generic picture.
 */
fun MetaPreview.showsAsText(): Boolean {
    if (poster.isNullOrBlank()) return true
    if (kind != "other") return false
    val fileLike = name.none { it.isWhitespace() } && name.count { it == '.' || it == '_' } >= 2
    return fileLike || name.length > 60 || ReleaseWords.containsMatchIn(name)
}

/**
 * Under a tile: the name (unless the tile itself shows it) and the year, which tells titles with the
 * same name apart. [room]: as high as with the name, for a tile that only now turned out to have no picture.
 */
@Composable
private fun TileCaption(name: String?, year: Int?, room: Boolean = false) {
    val first = name ?: year?.toString() ?: if (room) "" else return
    Text(
        first, style = MaterialTheme.typography.bodySmall, color = if (name != null) Palette.TextDim else Palette.TextFaint,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
    )
    if (year != null && (name != null || room)) {
        Text(
            if (name != null) year.toString() else "", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
            maxLines = 1, modifier = Modifier.padding(top = 1.dp),
        )
    }
}

/** A title's tile with what is under it. The name is there once: under the picture, or in its place. */
@Composable
private fun Tile(name: String, year: Int?, kind: String, shape: PosterShape, source: String?, asText: Boolean, light: PartLight, progress: Float? = null) {
    var failed by remember(source, LocalConnections.current) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().aspectRatio(Kinds.shape(kind, shape).ratio()).clip(MaterialTheme.shapes.small).lightsUp(light)) {
        if (asText || failed) TextTile(name, Modifier.fillMaxSize(), backdrop = source.takeIf { !failed }, icon = kindIcon(kind).takeIf { it != Icons.Rounded.Movie })
        else TitlePicture(kind, source, name, shape, Modifier.fillMaxSize(), showTitle = false, onFailed = { failed = true })
        if (progress != null && progress > 0f) ThinProgress(progress, Modifier.align(Alignment.BottomCenter))
    }
    TileCaption(name.takeIf { !asText && !failed }, year, room = failed)
}

@Composable
fun PosterCard(item: MetaPreview, width: Dp, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (onTv) return TvTile(remember(item) { item.front() }, item.posterShape, onClick, modifier, width = PosterWidth, asText = remember(item) { item.showsAsText() })
    val light = rememberPartLight()
    Column(modifier.width(width).asksAhead(item.kind, item.id).expectPictures(item.poster, item.background).clickable(light, onClick)) {
        val asText = remember(item.poster, item.name, item.kind) { item.showsAsText() }
        Tile(item.name, item.year, item.kind, item.posterShape, item.poster, asText, light)
    }
}

/** Fills the cell of a grid (the grid decides the width). */
@Composable
fun PosterTile(
    source: String?, name: String, shape: PosterShape, onClick: () -> Unit, modifier: Modifier = Modifier,
    progress: Float? = null, year: Int? = null, asFile: Boolean = false, kind: String = "",
    /** On a television: what the title card says while the remote is on it. */
    front: Front? = null, fresh: Int = 0, watched: Boolean = false,
) {
    if (onTv) return TvTile(front ?: Front(name, kind, name, poster = source), shape, onClick, modifier, progress = progress ?: 0f, fresh = fresh, asText = asFile, watched = watched)
    val light = rememberPartLight()
    Column(modifier.clickable(light, onClick)) { Tile(name, year, kind, shape, source, asText = asFile || source.isNullOrBlank(), light, progress) }
}

/** On a television the frame around the picture says where the remote is: nothing over the picture and its name. */
@Composable
fun Modifier.posterClick(touches: MutableInteractionSource, onClick: () -> Unit): Modifier =
    clickable(touches, if (onTv) null else LocalIndication.current, onClick = onClick)

@Composable
fun MutableInteractionSource.hasRemote(): Boolean = onTv && collectIsFocusedAsState().value

/** A flat progress line (no animation, cheap in lists). */
@Composable
fun ThinProgress(progress: Float, modifier: Modifier = Modifier, color: Color = Palette.Lamp, height: Dp = 3.dp) {
    Box(modifier.fillMaxWidth().height(height).background(Color(0x55000000))) {
        // A title only just started still shows that it was: a sliver, never nothing.
        val shown = progress.coerceIn(0f, 1f).let { if (it > 0f) it.coerceAtLeast(0.04f) else 0f }
        Box(Modifier.fillMaxWidth(shown).height(height).background(color))
    }
}

@Composable
fun RoundProgress(progress: Float, modifier: Modifier = Modifier, color: Color = Palette.Amber, height: Dp = 5.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(Palette.Line)) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(height).clip(RoundedCornerShape(50)).background(color))
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
    }
}

@Composable
fun MessageBox(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    if (compact) {
        CompactMessage(icon, title, modifier, detail, actionLabel, onAction)
        return
    }
    if (onTv) return MessagePage(title, detail, actionLabel, onAction, modifier, lit = icon != Icons.Rounded.CloudOff && icon != House.offline)
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(44.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, textAlign = TextAlign.Center)
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                MessageButton(actionLabel, onAction, Modifier.remotePlace(rememberRemotePlace(), "action", first = true))
            }
        }
    }
}

@Composable
private fun MessageButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (LocalDesk.current == null) Button(onClick, modifier) { Text(text) } else DeskButton(text, modifier, main = true, onClick = onClick)
}

/**
 * A [MessageBox] for little room (under filters, a phone on its side): the icon beside the
 * text, the button right under it, so the button is on screen without scrolling.
 */
@Composable
private fun CompactMessage(icon: ImageVector, title: String, modifier: Modifier, detail: String?, actionLabel: String?, onAction: (() -> Unit)?) {
    // On a computer it is in a column of lines, and starts where these do.
    val desk = LocalDesk.current != null
    Row(
        modifier.fillMaxWidth().padding(horizontal = if (desk) 12.dp else 8.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp, if (desk) Alignment.Start else Alignment.CenterHorizontally),
    ) {
        Icon(icon, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(32.dp))
        Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            if (actionLabel != null && onAction != null) {
                MessageButton(actionLabel, onAction, Modifier.padding(top = 6.dp))
            }
        }
    }
}

/**
 * For the frame around the pages. Android 8 gives a focus that was cleared to the first thing that takes one.
 * By touch that was a text field, and the keyboard came up again: the frame takes it. Not with keys, it would be one more stop.
 */
@Composable
fun Modifier.takesClearedFocus(): Modifier {
    if (LocalDesk.current != null) return this
    val input = LocalInputModeManager.current
    return focusProperties { canFocus = input.inputMode == InputMode.Touch }.focusTarget()
}

/** Large screen title with optional actions; pads for the status bar. [titleAlpha]: read when it is drawn. */
@Composable
fun ScreenHeader(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, titleAlpha: (() -> Float)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    // The menu says which page it is, and a remote has a button for Back.
    if (onTv) return Row(
        modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 14.dp, top = if (onBack == null) BarHeight else PageTop, bottom = 8.dp).heightIn(min = if (onBack == null) 0.dp else 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack == null) Spacer(Modifier.weight(1f)) else Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(start = if (onBack != null) ButtonSide else PageSide, end = PageSide - 12.dp, top = PageTop, bottom = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        }
        Text(
            title,
            style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).then(if (titleAlpha != null) Modifier.graphicsLayer { alpha = titleAlpha() } else Modifier),
        )
        actions()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = PageSide, end = PageSide - 12.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

/** A small rounded tag, e.g. the download state on an episode row. */
@Composable
fun Tag(text: String, color: Color, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

/**
 * A [MessageBox] inside a list of one item: it can be pulled down, so pull-to-refresh also
 * works on an empty or failed screen.
 */
@Composable
fun PullableMessage(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { MessageBox(icon, title, Modifier.fillParentMaxSize(), detail, actionLabel, onAction) }
    }
}

/** A local file for Coil (Android: `java.io.File`, iOS: an okio `Path`). */
expect fun localImageModel(path: String): Any
