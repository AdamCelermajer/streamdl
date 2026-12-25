package dev.streamdl.app.ui.common

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import dev.streamdl.app.ui.theme.Palette

/** In place of a large picture that is not there: a dark wall with a little light on it from above. */
@Composable
fun NoPicture(modifier: Modifier = Modifier) = Spacer(
    modifier.drawWithCache {
        val wall = Brush.verticalGradient(listOf(Palette.Slate, Palette.Ink))
        val light = Brush.radialGradient(
            listOf(Palette.Amber.copy(alpha = 0.12f), Color.Transparent), center = Offset(size.width / 2, 0f), radius = (size.width * 0.6f).coerceAtLeast(1f),
        )
        onDrawBehind {
            drawRect(wall)
            drawRect(light)
        }
    },
)
