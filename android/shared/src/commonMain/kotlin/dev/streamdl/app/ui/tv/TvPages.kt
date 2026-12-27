package dev.streamdl.app.ui.tv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.EpisodeArtwork
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.theme.poster

/** A page of rows: what it is about at the left, the rows at the right. */
internal val RowsFrom = 316.dp
internal val RowsWide = 588.dp

private val Value = Color(0xFFD8D0C5)

/** Over a few rows that belong together. */
@Composable
internal fun RowsHeading(text: String, first: Boolean, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 20.dp, top = if (first) 0.dp else 24.dp, bottom = 8.dp), style = poster(24, 28), maxLines = 1)

/** One line of a page of settings: what it is, and how it is set. [sign]: what OK does with it. */
@Composable
internal fun WideRow(name: String, value: String?, sign: ImageVector?, modifier: Modifier = Modifier, spoken: String? = null, onClick: () -> Unit) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.fillMaxWidth().height(48.dp).lit(on).clickable(touches, null, role = Role.Button, onClickLabel = spoken, onClick = onClick).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (value != null) Text(value, Modifier.widthIn(max = 300.dp), style = MaterialTheme.typography.labelLarge, color = shade(Value), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sign != null && on) Icon(sign, null, Modifier.size(20.dp))
        }
    }
}

/** A film or an episode as a line: its picture, its name, how it stands with it. [progress]: of a download, or of what was seen. */
@Composable
internal fun FilmRow(
    picture: String?, instead: String?, name: String, line: String, state: String?, progress: Float?, icon: ImageVector, does: String, modifier: Modifier = Modifier, menu: RowMenu, onClick: () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val on = touches.hasRemote()
    Row(
        modifier.fillMaxWidth().height(66.dp).lit(on).pressed(touches, menu, does, onClick).padding(start = 10.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Lit(on) {
            EpisodeArtwork(picture, instead, name, Modifier.size(89.dp, 50.dp).clip(RoundedCornerShape(5.dp)), showTitle = false)
            Column(Modifier.weight(1f).padding(start = 14.dp, end = 20.dp)) {
                Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val color = if (on) Stage.InkSoft else Stage.Mid
                    Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state != null) Text(state, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1)
                }
                if (progress != null) {
                    val track = if (on) Stage.Ink.copy(alpha = 0.2f) else Stage.Paper.copy(alpha = 0.2f)
                    val done = if (on) Stage.Ink else Stage.Lamp
                    Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(3.dp).drawBehind {
                        val round = CornerRadius(size.height / 2)
                        drawRoundRect(track, cornerRadius = round)
                        if (progress > 0f) drawRoundRect(done, size = Size(size.width * progress.coerceIn(0f, 1f), size.height), cornerRadius = round)
                    })
                }
            }
            Icon(icon, null, Modifier.size(22.dp), tint = shade(Value))
        }
        RowMenuPopup(menu)
    }
}

/** The window and the cat, small at the foot of a page. */
@Composable
internal fun SmallScene(x: Dp, y: Dp, scale: Float, light: Float = 0.8f) {
    val moves = remember { SceneMoves(wall = { light }) }
    Canvas(Modifier.fillMaxSize()) { windowScene(Offset((x + 20.dp * scale).toPx(), (y + 24.dp * scale).toPx()), scale.dp.toPx(), moves) }
}

/** Rows that pass under the menu are gone before they reach it. */
internal val MenuFoot = 72.dp

/** The upper end of a list on the dark room: what leaves there fades instead of being cut. */
@Composable
internal fun TopFade(list: LazyListState, start: Dp, top: Dp, width: Dp) {
    // (At its beginning nothing has left it: what the remote is on there keeps all its light.)
    if (list.canScrollBackward) Box(Modifier.padding(start = start, top = top).size(width, 18.dp).background(Brush.verticalGradient(listOf(Stage.Room, Stage.Room.copy(alpha = 0f)))))
}

/** Moving the remote scrolls nothing by itself: the page says where its list stands. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StandsStill(content: @Composable () -> Unit) = CompositionLocalProvider(LocalBringIntoViewSpec provides Still, content = content)

@OptIn(ExperimentalFoundationApi::class)
private object Still : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/** What just happened, said for a moment at the foot of the page. */
@Composable
internal fun TvNote(text: String) = Box(Modifier.fillMaxWidth().padding(start = TvSide - 18.dp, end = TvSide, bottom = 14.dp)) {
    Text(
        remember(text) { text.replace(Dots, ", ") }, Modifier.background(Stage.Rest.compositeOver(Stage.Room), RoundedCornerShape(18.dp)).padding(horizontal = 18.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = Stage.Paper, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

/** What a phone puts between two facts; here it is a comma. */
internal val Dots = Regex("[\\s\u00A0]*·[\\s\u00A0]*")
