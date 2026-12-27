package dev.streamdl.app.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Whether it is time to offer a way out while a stream does not start: not at once, most need a moment. */
@Composable
fun waitsForLong(): Boolean {
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(OTHERS_AFTER_MS)
        long = true
    }
    return long
}

@Composable
fun BoxScope.OthersAfterAWhile(onOtherStreams: () -> Unit) {
    if (waitsForLong()) {
        OutlinedButton(
            onClick = onOtherStreams,
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 24.dp),
        ) { Text("Other streams") }
    }
}

private const val OTHERS_AFTER_MS = 8_000L
