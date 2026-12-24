package dev.streamdl.app.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.streamdl.app.core.userMessage
import dev.streamdl.app.torrents.Torrents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings > Torrents, where the app can fetch them. */
@Composable
internal fun TorrentCard(say: (String) -> Unit) {
    val gate = Torrents.gate
    val prefs by gate.prefs.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Card("Torrents") {
        SwitchRow("Play and download torrents", prefs.enabled) { on ->
            scope.launch {
                try {
                    if (on) gate.turnOn() else gate.turnOff()
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    say(t.userMessage())
                }
            }
        }
    }
}
