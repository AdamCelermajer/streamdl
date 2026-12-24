package dev.streamdl.app.ui.common

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.request.crossfade
import dev.streamdl.app.platform.Platform
import okio.Path.Companion.toPath

/**
 * The app's one loader of pictures, with its cache on disk. It must be named before the first
 * picture is asked for, or Coil makes one of its own and later refuses this one: on Android the
 * player or the media controls can be the first (the system brings them back without the app's
 * main page), so the process names it when it starts.
 */
fun pictureLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
        .crossfade(true)
        .diskCache {
            DiskCache.Builder()
                .directory(Platform.current.imageCacheDir.toPath().resolve("posters"))
                .maxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .apply(Platform.current::setUpPictures)
        .build()
