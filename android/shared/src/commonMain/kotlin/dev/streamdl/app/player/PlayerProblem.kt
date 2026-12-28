package dev.streamdl.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.desk.hasFocusFirst
import dev.streamdl.app.ui.icons.ArrowBack
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette

/** What went wrong, in the place of the video, and the ways on from there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerProblem(message: String, canRetry: Boolean, canOther: Boolean, onRetry: () -> Unit, onOther: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
        }
        Column(
            Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 420.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // A long text in a large size scrolls: the buttons stay on the screen.
            Text(
                message, color = Palette.Text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                if (canRetry) Button(onClick = onRetry, modifier = Modifier.hasFocusFirst()) { Text("Try again") }
                if (canOther) OutlinedButton(onClick = onOther, modifier = if (canRetry) Modifier else Modifier.hasFocusFirst()) { Text("Other streams") }
                if (!canRetry && !canOther) Button(onClick = onBack, modifier = Modifier.hasFocusFirst()) { Text("Back") }
            }
        }
    }
}
