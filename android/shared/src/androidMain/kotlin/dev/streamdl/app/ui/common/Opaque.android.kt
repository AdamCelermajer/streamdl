package dev.streamdl.app.ui.common

import coil3.BitmapImage
import coil3.Image

internal actual fun Image.isOpaque(): Boolean = this is BitmapImage && !bitmap.hasAlpha()
