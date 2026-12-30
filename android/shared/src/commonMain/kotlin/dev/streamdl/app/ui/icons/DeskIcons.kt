// More of the same icons, for the desktop: see MaterialIcons.kt.

package dev.streamdl.app.ui.icons

import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private fun drawn(name: String, path: String): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
    ImageVector.Builder("Rounded.$name", 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}

val Icons.Rounded.FullScreen: ImageVector by drawn("FullScreen", "M7 14H5v5h5v-2H7zm-2-4h2V7h3V5H5zm12 7h-3v2h5v-5h-2zM14 5v2h3v3h2V5z")
val Icons.Rounded.FullScreenExit: ImageVector by drawn("FullScreenExit", "M5 16h3v3h2v-5H5zm3-8H5v2h5V5H8zm6 11h2v-3h3v-2h-5zm2-11V5h-2v5h5V8z")
val Icons.Rounded.ExpandMore: ImageVector by drawn("ExpandMore", "M7.41 8.59 12 13.17l4.59-4.58L18 10l-6 6-6-6z")
val Icons.Rounded.ChevronLeft: ImageVector by drawn("ChevronLeft", "M15.41 7.41 14 6l-6 6 6 6 1.41-1.41L10.83 12z")
val Icons.Rounded.ChevronRight: ImageVector by drawn("ChevronRight", "M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z")
val Icons.Rounded.DragHandle: ImageVector by drawn(
    "DragHandle",
    "M9 4a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm6-12a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4z",
)
val Icons.Rounded.Remove: ImageVector by drawn("Remove", "M5 11h14v2H5z")
val Icons.Rounded.GraphicEq: ImageVector by drawn("GraphicEq", "M7 18h2V6H7zm4 4h2V2h-2zM3 14h2v-4H3zm12 4h2V6h-2zm4-8v4h2v-4z")
val Icons.Rounded.SmallWindow: ImageVector by drawn(
    "SmallWindow",
    "M18 11h-6c-.55 0-1 .45-1 1v4c0 .55.45 1 1 1h6c.55 0 1-.45 1-1v-4c0-.55-.45-1-1-1zm5 8V4.98C23 3.88 22.1 3 21 3H3c-1.1 0-2 .88-2 1.98V19c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2zm-3 .02H4c-.55 0-1-.45-1-1V5.97c0-.55.45-1 1-1h16c.55 0 1 .45 1 1v12.05c0 .55-.45 1-1 1z",
)
