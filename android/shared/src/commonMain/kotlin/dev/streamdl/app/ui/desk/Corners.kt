package dev.streamdl.app.ui.desk

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** The corners of a button or a field that is on a page for both: [touch], and small ones on a computer. */
@Composable
internal fun corners(touch: Shape): Shape = if (LocalDesk.current == null) touch else RoundedCornerShape(8.dp)
