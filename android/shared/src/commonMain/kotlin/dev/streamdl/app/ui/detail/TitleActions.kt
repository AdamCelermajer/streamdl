package dev.streamdl.app.ui.detail

import androidx.compose.foundation.combinedClickable
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.RowAction
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.Blank
import dev.streamdl.app.ui.common.BlankLine
import dev.streamdl.app.ui.common.Button
import dev.streamdl.app.ui.common.PageSide
import dev.streamdl.app.ui.common.TextScale
import dev.streamdl.app.ui.common.fittingTextScale
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.icons.Download
import dev.streamdl.app.ui.icons.DownloadDone
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.streams.ArrowState
import dev.streamdl.app.ui.streams.Ring
import dev.streamdl.app.ui.theme.Palette
import dev.streamdl.app.ui.theme.Stage
import dev.streamdl.app.ui.tv.Show

// Under the big button of a title's page: a row of small ones, each an icon over one word. Every one
// has its place and the row its height, whatever they show: nothing on the page moves by a tap.

/** The most there are. */
private const val PLACES = 5

/** The big button is not wider than this, and the row neither. */
internal val ActionsWidth = 420.dp
internal val BigButtonHeight = 50.dp
private val RowHeight = 64.dp

/** The widest words of the row. */
private val Names = listOf("Download", "Watched", "Streams", "Library", "Trailer")

/** One of the row. [spoken]: what a screen reader says in place of the [label]; [state]: what it says after it. */
internal class TitleAction(
    val label: String,
    val color: Color = Palette.TextDim,
    val spoken: String? = null,
    val state: String? = null,
    /** What a tap does, for a screen reader. */
    val does: String? = null,
    val enabled: Boolean = true,
    /** After a long press. */
    val menu: List<RowAction> = emptyList(),
    val icon: @Composable () -> Unit,
    val onClick: () -> Unit,
) {
    /** On a button of its own, where one word under an icon says too little. */
    val words: String get() = if (label == "Streams") "Other versions" else label

    constructor(
        label: String, icon: ImageVector, color: Color = Palette.TextDim, spoken: String? = null, state: String? = null, does: String? = null, enabled: Boolean = true, menu: List<RowAction> = emptyList(), onClick: () -> Unit,
    ) : this(label, color, spoken, state, does, enabled, menu, { Icon(icon, contentDescription = null, tint = if (onTv) shade(Stage.Paper) else color, modifier = Modifier.size(24.dp)) }, onClick)
}

@Composable
private fun place(): Dp = (windowDp().width.dp - 24.dp).coerceAtMost(ActionsWidth + 16.dp) / PLACES

@Composable
internal fun TitleActions(actions: List<TitleAction>, modifier: Modifier = Modifier) {
    val place = place()
    val scale = fittingTextScale(Names, MaterialTheme.typography.labelSmall, place.value - 4)
    Row(modifier.fillMaxWidth().padding(horizontal = if (onTv) PageSide else 12.dp).height(RowHeight)) {
        TextScale(scale) {
            actions.forEach { action ->
                val menu = rememberRowMenu(action.menu)
                Column(
                    Modifier.width(place).height(RowHeight).clip(MaterialTheme.shapes.medium)
                        .combinedClickable(
                            interactionSource = null, indication = markIn(MaterialTheme.shapes.medium), enabled = action.enabled, role = Role.Button, onClickLabel = action.does,
                            onLongClickLabel = if (menu.hasActions) "More" else null, onLongClick = if (menu.hasActions) menu::show else null, onClick = action.onClick,
                        )
                        .semantics { action.state?.let { stateDescription = it } },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        RowMenuPopup(menu)
                        action.icon()
                    }
                    Text(
                        action.label, style = MaterialTheme.typography.labelSmall, color = action.color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        modifier = if (action.spoken != null) Modifier.semantics { contentDescription = action.spoken } else Modifier,
                    )
                }
            }
        }
    }
}

/** The film's download: starts it, says how far it is, pauses it and lets it go on. */
internal fun downloadAction(arrow: ArrowState, onDownload: () -> Unit, onPress: () -> Unit, onShow: () -> Unit, menu: List<RowAction>): TitleAction = when (arrow) {
    ArrowState.Idle -> TitleAction("Download", Icons.Rounded.Download, onClick = onDownload)
    ArrowState.Starting -> TitleAction(
        "Download", state = "Finding a stream", enabled = false,
        icon = { CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp), color = Palette.Amber) }, onClick = {},
    )
    ArrowState.Queued -> TitleAction("Queued", Icons.Rounded.Schedule, does = "Pause the download", menu = menu, onClick = onPress)
    is ArrowState.Running -> TitleAction(
        "${(arrow.progress * 100).toInt()}%", Palette.Amber, state = "Downloading", does = "Pause the download", menu = menu, icon = { Ring(arrow.progress, Palette.Amber, 22.dp) }, onClick = onPress,
    )
    is ArrowState.Paused -> TitleAction("Paused", Icons.Rounded.Pause, does = "Resume the download", menu = menu, onClick = onPress)
    ArrowState.Failed -> TitleAction("Failed", Icons.Rounded.Refresh, Palette.Rose, does = "Retry the download", menu = menu, onClick = onPress)
    ArrowState.Done -> TitleAction("Saved", Icons.Rounded.DownloadDone, Palette.Mint, state = "Downloaded", does = "Show the downloads", onClick = onShow)
}

/** Where the big button and the row will be. */
@Composable
internal fun BlankActions(places: Int, modifier: Modifier = Modifier) {
    Column(modifier) {
        Blank(Modifier.padding(horizontal = PageSide, vertical = 8.dp).width((windowDp().width.dp - 40.dp).coerceAtMost(ActionsWidth)).height(BigButtonHeight))
        Row(Modifier.padding(horizontal = if (onTv) PageSide else 12.dp).height(RowHeight)) {
            repeat(places) {
                Column(Modifier.width(place()).height(RowHeight), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Blank(Modifier.size(24.dp))
                    BlankLine(MaterialTheme.typography.labelSmall, 40.dp)
                }
            }
        }
    }
}
