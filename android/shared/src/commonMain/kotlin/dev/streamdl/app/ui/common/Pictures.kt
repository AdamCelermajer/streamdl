package dev.streamdl.app.ui.common

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.crossfade
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import okio.Path.Companion.toPath

/**
 * Only a picture that had to be fetched fades in. One that is on the device is there in a moment, and
 * fading it in from an empty place at every visit looks like blinking. (Coil fades all but those it has in memory.)
 */
private object NoFadeFromDisk : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val result = chain.proceed()
        return if (result is SuccessResult && result.dataSource == DataSource.DISK) result.copy(dataSource = DataSource.MEMORY_CACHE) else result
    }
}

/**
 * The app's one loader of pictures, with its cache on disk. It must be named before the first
 * picture is asked for, or Coil makes one of its own and later refuses this one: on Android the
 * player or the media controls can be the first (the system brings them back without the app's
 * main page), so the process names it when it starts.
 */
fun pictureLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
        .crossfade(!Platform.current.weak)
        // (Coil's own four at a time would be all of a slow processor.)
        .apply { if (Platform.current.weak) decoderCoroutineContext(ioDispatcher.limitedParallelism(2)) }
        // A quarter of what the app may use: Home's posters are still there after a few titles were looked at.
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, if (Platform.current.weak) 0.12 else 0.25).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(Platform.current.imageCacheDir.toPath().resolve("posters"))
                .maxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .components {
            add(NoFadeFromDisk)
            Platform.current.setUpPictures(this)
        }
        .build()
