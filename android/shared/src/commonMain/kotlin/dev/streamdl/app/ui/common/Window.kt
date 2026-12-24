package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable

/** The window's size in dp (Android: `Configuration.screenWidthDp`/`screenHeightDp`). */
data class WindowDp(val width: Int, val height: Int) {
    val landscape: Boolean get() = width > height
}

@Composable
expect fun windowDp(): WindowDp
