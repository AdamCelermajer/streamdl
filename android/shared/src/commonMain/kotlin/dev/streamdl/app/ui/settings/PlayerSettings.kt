package dev.streamdl.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.ui.theme.Palette

/** Settings > Player. The player reads the choice each time ([PlayerPrefs.autoplayNext]). */
@Composable
internal fun PlayerSettings() {
    val prefs = remember { PlayerPrefs(Platform.current.settings("player")) }
    var autoplay by remember { mutableStateOf(prefs.autoplayNext) }
    SwitchRow("Play next episode automatically", autoplay) {
        autoplay = it
        prefs.autoplayNext = it
    }
}

/** A setting that is on or off: the whole row is the switch. */
@Composable
internal fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}
