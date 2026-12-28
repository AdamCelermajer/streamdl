package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

@Composable
actual fun windowDp(): WindowDp {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { WindowDp(size.width.toDp().value.toInt(), size.height.toDp().value.toInt()) }
}
