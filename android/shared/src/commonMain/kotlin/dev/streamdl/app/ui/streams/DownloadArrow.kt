package dev.streamdl.app.ui.streams

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.ui.common.Lit
import dev.streamdl.app.ui.common.RowMenu
import dev.streamdl.app.ui.common.RowMenuPopup
import dev.streamdl.app.ui.common.hasRemote
import dev.streamdl.app.ui.common.lit
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.common.onTv
import dev.streamdl.app.ui.common.rememberRowMenu
import dev.streamdl.app.ui.common.shade
import dev.streamdl.app.ui.icons.ArrowDownward
import dev.streamdl.app.ui.icons.DownloadDone
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.icons.Pause
import dev.streamdl.app.ui.icons.Refresh
import dev.streamdl.app.ui.icons.Schedule
import dev.streamdl.app.ui.theme.Palette

/** What a download arrow shows. */
internal sealed interface ArrowState {
    data object Idle : ArrowState
    data object Starting : ArrowState
    data object Queued : ArrowState
    data class Running(val progress: Float) : ArrowState
    data class Paused(val progress: Float) : ArrowState
    data object Failed : ArrowState
    data object Done : ArrowState
}

internal fun arrowState(item: DownloadItem?, done: Boolean, starting: Boolean): ArrowState = when {
    item != null -> when (item.state) {
        DownloadState.QUEUED, DownloadState.PREPARING -> ArrowState.Queued
        DownloadState.DOWNLOADING -> ArrowState.Running(item.progress)
        DownloadState.PAUSED -> ArrowState.Paused(item.progress)
        DownloadState.FAILED -> ArrowState.Failed
        DownloadState.COMPLETED -> ArrowState.Done
    }
    done -> ArrowState.Done
    starting -> ArrowState.Starting
    else -> ArrowState.Idle
}

/**
 * The download button of one stream, or of one episode (which stream is then the app's choice).
 * It shows how far the download is; a tap starts, pauses, resumes or retries it, a long press opens
 * its [menu]. A finished download is shown, it is not a button.
 */
@Composable
internal fun DownloadArrow(
    arrow: ArrowState,
    /** What is downloaded, for a screen reader: "Download [spoken]". */
    spoken: String,
    /** A tap on the idle arrow does something. */
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: RowMenu = rememberRowMenu(emptyList()),
    /** Said after "Download [spoken]" when the arrow is not [enabled]. */
    whyNot: String? = null,
    icon: Painter = rememberVectorPainter(Icons.Rounded.ArrowDownward),
    /** A circle around the arrow; without it only the icon (the arrow of every row of a list). */
    outlined: Boolean = true,
) {
    val active = enabled || arrow !is ArrowState.Idle
    // The mark is smaller than what a finger can hit.
    val mark = if (outlined) 40.dp else 32.dp
    val touches = if (onTv) remember { MutableInteractionSource() } else null
    val on = touches?.hasRemote() == true
    Box(
        modifier
            .size(48.dp)
            .then(if (onTv) Modifier.lit(on) else Modifier.clip(CircleShape))
            .combinedClickable(
                interactionSource = touches, indication = if (onTv) null else markIn(CircleShape),
                enabled = when (arrow) {
                    is ArrowState.Idle -> enabled
                    is ArrowState.Starting, is ArrowState.Done -> false
                    else -> true
                },
                onClickLabel = when (arrow) {
                    is ArrowState.Failed -> "Retry the download of $spoken"
                    is ArrowState.Paused -> "Resume the download of $spoken"
                    is ArrowState.Running, is ArrowState.Queued -> "Pause the download of $spoken"
                    else -> "Download $spoken"
                },
                role = Role.Button,
                onLongClickLabel = if (menu.hasActions) "More" else null,
                onLongClick = if (menu.hasActions) menu::show else null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        RowMenuPopup(menu)
        Lit(on) {
        val ring = when (arrow) {
            is ArrowState.Done -> Palette.Mint
            is ArrowState.Failed -> Palette.Rose
            is ArrowState.Running, is ArrowState.Paused -> null
            else -> if (active) Palette.Outline else Palette.Line
        }
        if (outlined && ring != null && !onTv) Box(Modifier.size(mark).border(1.dp, ring, CircleShape))
        when (arrow) {
            is ArrowState.Idle -> Icon(
                icon, contentDescription = if (!enabled && whyNot != null) "Download $spoken. $whyNot" else "Download $spoken",
                tint = shade(if (active) Palette.TextDim else Palette.Outline), modifier = Modifier.size(22.dp),
            )
            is ArrowState.Starting -> CircularProgressIndicator(
                strokeWidth = 2.dp, modifier = Modifier.size(20.dp).semantics { contentDescription = "Starting the download of $spoken" }, color = Palette.Amber,
            )
            is ArrowState.Queued -> Icon(Icons.Rounded.Schedule, contentDescription = "Waiting to download", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            is ArrowState.Running -> {
                Ring(arrow.progress, Palette.Amber, mark)
                val percent = (arrow.progress * 100).toInt()
                Text("$percent", style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = Palette.Amber, modifier = Modifier.semantics { contentDescription = "Downloading, $percent percent" })
            }
            is ArrowState.Paused -> {
                Ring(arrow.progress, Palette.TextDim, mark)
                Icon(Icons.Rounded.Pause, contentDescription = "Paused, ${(arrow.progress * 100).toInt()} percent", tint = Palette.TextDim, modifier = Modifier.size(18.dp))
            }
            is ArrowState.Failed -> Icon(Icons.Rounded.Refresh, contentDescription = "Download failed", tint = Palette.Rose, modifier = Modifier.size(20.dp))
            is ArrowState.Done -> Icon(Icons.Rounded.DownloadDone, contentDescription = "Downloaded", tint = Palette.Mint, modifier = Modifier.size(22.dp))
        }
    } }
}

/** How far it is, on a whole circle. */
@Composable
internal fun Ring(progress: Float, color: Color, size: Dp) = CircularProgressIndicator(
    progress = { progress.coerceIn(0f, 1f) }, strokeWidth = 2.5.dp, modifier = Modifier.size(size), color = color, trackColor = Palette.Line, gapSize = 0.dp,
)
