package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun windowDp(): WindowDp {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    return WindowDp((size.width / density).toInt(), (size.height / density).toInt())
}
