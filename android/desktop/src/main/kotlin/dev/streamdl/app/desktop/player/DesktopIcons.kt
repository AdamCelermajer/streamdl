package dev.streamdl.app.desktop.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Four corners; [inwards]: they point to the middle. */
private fun corners(name: String, inwards: Boolean): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            // How far from the middle the bend and the two ends of each corner are.
            val bend = if (inwards) 4f else 8f
            val end = if (inwards) 8f else 4f
            for ((x, y) in listOf(1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f)) {
                moveTo(12 - x * bend, 12 - y * end)
                lineTo(12 - x * bend, 12 - y * bend)
                lineTo(12 - x * end, 12 - y * bend)
            }
        }
    }.build()

internal val FullScreenEnter = corners("FullScreenEnter", inwards = false)
internal val FullScreenExit = corners("FullScreenExit", inwards = true)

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
