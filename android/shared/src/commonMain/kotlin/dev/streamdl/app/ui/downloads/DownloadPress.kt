package dev.streamdl.app.ui.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.ui.AppViewModel
import dev.streamdl.app.ui.common.RowAction
import dev.streamdl.app.ui.desk.MenuLine
import dev.streamdl.app.ui.icons.House

// What the button of a download does, the same on every page and system: a press pauses it or lets
// it go on, its menu can also cancel it.

/** What a press does. [label]: as a line of a menu. */
internal enum class Press(val label: String) { Pause("Pause"), Resume("Resume"), Retry("Try again") }

/**
 * What the next press on a download does. The list of downloads is a moment behind what was asked
 * for: a second quick press undoes the first, whatever the list still says.
 */
internal class Presses {
    private val asked = HashMap<String, Press>()

    /** Null: there is nothing to do. */
    fun next(item: DownloadItem): Press? {
        val last = asked[item.id]
        val press = when {
            item.state == DownloadState.COMPLETED -> null
            // (Pressed twice for good measure.)
            last == Press.Retry && item.state == DownloadState.FAILED -> null
            last == Press.Pause -> Press.Resume
            last != null -> Press.Pause
            else -> pressOf(item.state)
        }
        if (press != null) asked[item.id] = press
        return press
    }

    /** The list says so now, or the download is gone. */
    fun seen(items: List<DownloadItem>) {
        if (asked.isEmpty()) return
        val states = items.associate { it.id to it.state }
        asked.entries.removeAll { (id, press) ->
            when (val state = states[id]) {
                null -> true
                DownloadState.FAILED -> press != Press.Retry
                else -> (state == DownloadState.PAUSED) == (press == Press.Pause)
            }
        }
    }

    /** It could not be done. */
    fun forget(id: String) {
        asked.remove(id)
    }
}

internal fun pressOf(state: DownloadState): Press? = when (state) {
    DownloadState.COMPLETED -> null
    DownloadState.FAILED -> Press.Retry
    DownloadState.PAUSED -> Press.Resume
    else -> Press.Pause
}

/** The menu of a download's button. Without a download: none. */
internal fun downloadActions(app: AppViewModel, item: DownloadItem?): List<RowAction> {
    val press = item?.let { pressOf(it.state) } ?: return emptyList()
    return listOf(
        RowAction(press.label, icon = when (press) { Press.Pause -> House.pause; Press.Resume -> House.play; Press.Retry -> House.retry }) { app.pressDownload(item.id) },
        RowAction(cancelLabel(item.state), danger = true, icon = House.close) { app.askCancel(item) },
    )
}

/** The same on a computer. */
internal fun downloadMenuLines(app: AppViewModel, item: DownloadItem?): List<MenuLine> = downloadActions(app, item).map { MenuLine(it.label, danger = it.danger, run = it.run) }

private fun cancelLabel(state: DownloadState) = if (state == DownloadState.FAILED) "Remove download" else "Cancel download"

/** Gigabytes are not thrown away by a slip. */
internal fun cancelQuestion(app: AppViewModel, item: DownloadItem) =
    PendingDelete("Cancel this download?", listOf(item.title, item.subtitle).filter { it.isNotBlank() }.joinToString(" "), confirm = "Cancel download") { app.cancel(item.id) }

/** The question of [AppViewModel.askCancel], over whatever page is shown. */
@Composable
internal fun CancelQuestion(app: AppViewModel) {
    val item by app.cancelling.collectAsStateWithLifecycle()
    ConfirmDelete(item?.let { cancelQuestion(app, it) }) { app.askCancel(null) }
}
