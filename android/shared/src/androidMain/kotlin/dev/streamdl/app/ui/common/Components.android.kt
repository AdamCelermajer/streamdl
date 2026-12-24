package dev.streamdl.app.ui.common

import java.io.File

actual fun localImageModel(path: String): Any = File(path)
