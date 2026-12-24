package dev.streamdl.app.core

import kotlinx.coroutines.CoroutineDispatcher

/** `ioDispatcher` (it is not in kotlinx.coroutines' common API). */
expect val ioDispatcher: CoroutineDispatcher
