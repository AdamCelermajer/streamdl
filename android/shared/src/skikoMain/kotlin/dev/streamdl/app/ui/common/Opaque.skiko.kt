package dev.streamdl.app.ui.common

import coil3.Image

/** (Not asked: only a television leaves out what a picture hides, and there every picture is unpacked with room for alpha.) */
internal actual fun Image.isOpaque(): Boolean = false
