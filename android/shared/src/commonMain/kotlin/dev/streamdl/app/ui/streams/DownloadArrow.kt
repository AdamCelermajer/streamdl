package dev.streamdl.app.ui.streams

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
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
 * It shows how far the download is; a tap starts, resumes or retries it. A running or finished
 * download is shown, it is not a button.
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
    /** Said after "Download [spoken]" when the arrow is not [enabled]. */
    whyNot: String? = null,
    icon: ImageVector = Icons.Rounded.ArrowDownward,
    /** A circle around the arrow; without it only the icon (the arrow of every row of a list). */
    outlined: Boolean = true,
) {
    val active = enabled || arrow !is ArrowState.Idle
    val ring = when (arrow) {
        is ArrowState.Done -> Palette.Mint
        is ArrowState.Failed -> Palette.Rose
        else -> if (active) Palette.Cyan else Palette.Line
    }
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .then(
                if (outlined) Modifier.border(1.5.dp, ring.copy(alpha = if (arrow is ArrowState.Running || arrow is ArrowState.Paused) 0.25f else 0.8f), CircleShape)
                else Modifier,
            )
            .clickable(
                enabled = when (arrow) {
                    is ArrowState.Idle -> enabled
                    is ArrowState.Failed, is ArrowState.Paused -> true
                    else -> false
                },
                onClickLabel = when (arrow) {
                    is ArrowState.Failed -> "Retry the download of $spoken"
                    is ArrowState.Paused -> "Resume the download of $spoken"
                    else -> "Download $spoken"
                },
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        when (arrow) {
            is ArrowState.Idle -> Icon(
                icon, contentDescription = if (!enabled && whyNot != null) "Download $spoken. $whyNot" else "Download $spoken",
                tint = if (active) Palette.Cyan else Palette.TextFaint, modifier = Modifier.size(22.dp),
            )
            is ArrowState.Starting -> CircularProgressIndicator(
                strokeWidth = 2.dp, modifier = Modifier.size(20.dp).semantics { contentDescription = "Starting the download of $spoken" }, color = Palette.Cyan,
            )
            is ArrowState.Queued -> Icon(Icons.Rounded.Schedule, contentDescription = "Queued", tint = Palette.Cyan, modifier = Modifier.size(20.dp))
            is ArrowState.Running -> {
                CircularProgressIndicator(progress = { arrow.progress.coerceIn(0f, 1f) }, strokeWidth = 2.5.dp, modifier = Modifier.size(44.dp), color = Palette.Cyan, trackColor = Color.Transparent)
                Text("${(arrow.progress * 100).toInt()}", style = MaterialTheme.typography.labelSmall, color = Palette.Cyan)
            }
            is ArrowState.Paused -> {
                CircularProgressIndicator(progress = { arrow.progress.coerceIn(0f, 1f) }, strokeWidth = 2.5.dp, modifier = Modifier.size(44.dp), color = Palette.TextDim, trackColor = Color.Transparent)
                Icon(Icons.Rounded.Pause, contentDescription = "Paused, tap to resume", tint = Palette.TextDim, modifier = Modifier.size(20.dp))
            }
            is ArrowState.Failed -> Icon(Icons.Rounded.Refresh, contentDescription = "Failed, tap to retry", tint = Palette.Rose, modifier = Modifier.size(20.dp))
            is ArrowState.Done -> Icon(Icons.Rounded.DownloadDone, contentDescription = "Downloaded", tint = Palette.Mint, modifier = Modifier.size(22.dp))
        }
    }
}
