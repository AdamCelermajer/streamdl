package dev.streamdl.app.ui.common

import okio.Path.Companion.toPath

actual fun localImageModel(path: String): Any = path.toPath()
