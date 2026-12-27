package dev.streamdl.app.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.desk.DeskText
import dev.streamdl.app.ui.desk.KeptFocus
import dev.streamdl.app.ui.desk.PageSide
import dev.streamdl.app.ui.desk.SideRow
import dev.streamdl.app.ui.desk.keepsFocus
import dev.streamdl.app.ui.desk.posterWidth
import dev.streamdl.app.ui.desk.press
import dev.streamdl.app.ui.icons.Ph
import dev.streamdl.app.ui.theme.Palette

// A line of pictures on a computer, with its heading: on Home and in the search.

private val RowGap = 18.dp

/** Under a line of pictures, before the next heading. */
internal val LinesGap = 38.dp

private val HeadText get() = DeskText.Head.copy(fontSize = 21.sp)

/** A still of something in progress, or a wide poster: as large beside the posters as drawn. */
@Composable
internal fun stillWidth(): Dp = posterWidth() * (300f / 206f)

/** [pictures]: how high they are. [onAll]: all of it, on a page of its own. [sideways]: how the keys move the line. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PictureLine(
    title: String, pictures: Dp, kept: KeptFocus, onAll: (() -> Unit)? = null, state: LazyListState = rememberLazyListState(),
    sideways: BringIntoViewSpec = LocalBringIntoViewSpec.current, content: LazyListScope.() -> Unit,
) {
    val mouse = remember { MutableInteractionSource() }
    Column(if (onAll == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().hoverable(mouse)) {
        if (onAll == null) Text(
            title, style = HeadText, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = PageSide, end = PageSide, bottom = 14.dp).semantics { heading() },
        ) else AllOf(title, mouse, kept, onAll)
        CompositionLocalProvider(LocalBringIntoViewSpec provides sideways) {
            // (Cut where its first picture starts, but not the line around that one.)
            SideRow(Modifier.padding(start = PageSide - RingRoom), state, PaddingValues(start = RingRoom, end = PageSide), RowGap, pictures, content)
        }
    }
}

/** A heading that leads to all there is of it: it has an arrow while the mouse is over the line, or the keys are on it. */
@Composable
private fun AllOf(title: String, mouse: InteractionSource, kept: KeptFocus, onAll: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val over = mouse.collectIsHoveredAsState()
    val focused = source.collectIsFocusedAsState()
    val input = LocalInputModeManager.current
    Row(
        Modifier.padding(start = PageSide - 8.dp, end = PageSide, bottom = 10.dp).keepsFocus(kept, "all of $title").press(label = "See all of $title", source = source, onClick = onAll)
            .padding(horizontal = 8.dp, vertical = 4.dp).semantics { heading() },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = HeadText, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Icon(
            Ph.Right, contentDescription = null, tint = Palette.TextDim,
            modifier = Modifier.size(18.dp).graphicsLayer { alpha = if (over.value || focused.value && input.inputMode == InputMode.Keyboard) 1f else 0f },
        )
    }
}

/** The titles of a catalog in a [PictureLine]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PosterLine(row: CatalogRow, kept: KeptFocus, onOpen: (MetaPreview) -> Unit, onAll: (() -> Unit)? = null, sideways: BringIntoViewSpec = LocalBringIntoViewSpec.current) {
    val poster = posterWidth()
    val wide = stillWidth()
    PictureLine(row.title, if (row.items.firstOrNull()?.posterShape == PosterShape.LANDSCAPE) wide * 9 / 16 else poster * 1.5f, kept, onAll, sideways = sideways) {
        items(row.items, key = { it.id }, contentType = { "poster" }) { item ->
            TitlePoster(item, onClick = { onOpen(item) }, Modifier.keepsFocus(kept, "${row.id} ${item.id}").width(if (item.posterShape == PosterShape.LANDSCAPE) wide else poster), keys = true)
        }
    }
}

/** Where a line of pictures will be. [stills]: of what goes on. */
@Composable
internal fun BlankPictureLine(stills: Boolean = false) {
    val width = if (stills) stillWidth() else posterWidth()
    Column(Modifier.fillMaxWidth()) {
        BlankLine(HeadText, 170.dp, Modifier.padding(start = PageSide, bottom = 14.dp))
        Row(Modifier.padding(start = PageSide).fillMaxWidth().clipToBounds().wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(RowGap)) {
            repeat((windowDp().width / width.value).toInt() + 1) {
                if (stills) Box(Modifier.padding(bottom = 46.dp).width(width).aspectRatio(16f / 9f).background(Palette.Slate, PictureShape)) else BlankTile(Modifier.width(width))
            }
        }
    }
}
