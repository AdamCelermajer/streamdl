package dev.streamdl.app.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.StorageStats
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.DownloadFolder.Usual
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.settings.ButtonRow
import dev.streamdl.app.ui.theme.Palette

private fun videos(n: Int) = if (n == 1) "1 video" else "$n videos"

/** Settings, Downloads: where they go, and what is still somewhere else. */
@Composable
internal fun FolderSettings(app: AppViewModel, folder: DownloadFolder, stats: StorageStats?) {
    val now by folder.now.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    Text(now.name, style = MaterialTheme.typography.titleSmall)
    ButtonRow {
        Box {
            OutlinedButton(onClick = { choosing = true }) { Text("Change folder") }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }, containerColor = Palette.SlateHigh) {
                Usual.entries.filter { it != now.usual }.forEach { usual ->
                    DropdownMenuItem(
                        text = { Text(folder.nameOf(usual)) },
                        onClick = {
                            choosing = false
                            app.changeFolder { it.use(usual) }
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Choose a folder") },
                    onClick = {
                        choosing = false
                        app.changeFolder { it.pick() }
                    },
                )
            }
        }
        if (now.canOpen) OutlinedButton(onClick = { app.changeFolder { it.open() } }) { Text("Open folder") }
    }
    if (stats != null && (stats.moving || stats.elsewhere > 0)) MoveRow(app, stats, Modifier)
}

/** "3 videos in another folder: Move", and while they are moved. */
@Composable
internal fun MoveRow(app: AppViewModel, stats: StorageStats, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (stats.moving) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 10.dp).size(16.dp))
        Text(
            if (stats.moving) "Moving ${videos(stats.elsewhere)}" else "${videos(stats.elsewhere)} in another folder",
            style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { if (stats.moving) app.stopMoving() else app.moveLibrary() }) { Text(if (stats.moving) "Stop" else "Move") }
    }
}

/** Once for every folder: the videos that are in another one can come along. */
@Composable
internal fun MoveQuestion(app: AppViewModel, folder: DownloadFolder, stats: StorageStats?) {
    val now by folder.now.collectAsStateWithLifecycle()
    val asked = remember { Platform.current.settings("library") }
    var answered by remember(now.name) { mutableStateOf(asked.getString(KEY_ASKED) == now.name) }
    if (stats == null || stats.moving || stats.elsewhere == 0 || answered) return
    fun answer(move: Boolean) {
        asked.putString(KEY_ASKED, now.name)
        answered = true
        if (move) app.moveLibrary()
    }
    AlertDialog(
        onDismissRequest = { answer(false) },
        title = { Text("Move ${videos(stats.elsewhere)}?") },
        text = { Text(if (now.usual == Usual.APP_ONLY) "Downloads are now kept in the app only." else "Downloads now go to ${now.name}.") },
        confirmButton = { TextButton(onClick = { answer(true) }) { Text("Move") } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text("Not now") } },
        containerColor = Palette.Slate,
    )
}

private const val KEY_ASKED = "asked-to-move"
