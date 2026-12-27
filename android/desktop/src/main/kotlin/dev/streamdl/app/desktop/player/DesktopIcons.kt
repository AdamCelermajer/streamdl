package dev.streamdl.app.desktop.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** A loudspeaker, crossed out. */
internal val VolumeOff: ImageVector = ImageVector.Builder("VolumeOff", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.White)) {
        moveTo(3f, 9f)
        lineTo(7f, 9f)
        lineTo(12f, 4.5f)
        lineTo(12f, 19.5f)
        lineTo(7f, 15f)
        lineTo(3f, 15f)
        close()
    }
    path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
        moveTo(16f, 9.5f)
        lineTo(21f, 14.5f)
        moveTo(21f, 9.5f)
        lineTo(16f, 14.5f)
    }
}.build()
