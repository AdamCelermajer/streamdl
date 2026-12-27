package dev.streamdl.app.player

import androidx.compose.foundation.layout.fillMaxSize
import dev.streamdl.app.ui.common.onTv
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.theme.Palette

/** How near the first picture is. */
@Composable
fun StartBar(progress: Float) {
    val shown by animateFloatAsState(progress, tween(900, easing = LinearEasing), label = "start")
    LinearProgressIndicator(
        progress = { shown }, color = Palette.Amber, trackColor = Color.White.copy(alpha = 0.2f), drawStopIndicator = {},
        modifier = if (onTv) Modifier.fillMaxSize() else Modifier.padding(bottom = 14.dp).width(220.dp).height(4.dp),
    )
}
