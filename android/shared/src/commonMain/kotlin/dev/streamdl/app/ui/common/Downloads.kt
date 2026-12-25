package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.ui.AppViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The downloads that are [wanted]; nothing is drawn again when only others move on. [keys]: what [wanted] goes by. */
@Composable
internal fun rememberDownloads(app: AppViewModel, vararg keys: Any?, wanted: (DownloadItem) -> Boolean): State<List<DownloadItem>> =
    remember(app, *keys) { app.downloads.map { it.filter(wanted) }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(remember(app, *keys) { app.downloads.value.filter(wanted) })
