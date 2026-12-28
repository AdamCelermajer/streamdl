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
import coil3.size.pxOrElse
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

private val Sized = Regex("""(?:/t/p/|/\d+/\d+/)(original|w\d+)(?:/[^/]+)?\.jpg$""")
private val Widths = listOf(300, 500, 780, 1280)

/** The address of a picture for a place of [width] pixels, where it says how wide the picture is. Null: the one that is named is right. */
internal fun fitted(address: String, width: Int): String? {
    val named = Sized.find(address)?.groups?.get(1) ?: return null
    // (A tenth too few is not seen.)
    val width = Widths.firstOrNull { it * 10 >= width * 9 } ?: return null
    return if (width < (named.value.drop(1).toIntOrNull() ?: Int.MAX_VALUE)) address.replaceFirst("/${named.value}", "/w$width") else null
}

/** The address of a large picture, and those it can have been fetched under in its place ([fitted]). */
internal fun inEachWidth(address: String): List<String> = (listOf(address) + listOf(780, 1280).mapNotNull { fitted(address, it) }).distinct()

/** No larger pictures than their places. If there is none of that size, the one that was named. */
private object Fitted : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val address = request.data as? String
        val width = chain.size.width.pxOrElse { 0 }
        val height = chain.size.height.pxOrElse { 0 }
        // (With a name of its own it is made small of the one that is there.)
        if (address == null || width == 0 || request.memoryCacheKey != null) return chain.proceed()
        // A wide picture that fills a place higher than itself is cut at its sides.
        val fitted = fitted(address, if (height < width) maxOf(width, height * 16 / 9) else width) ?: return chain.proceed()
        return chain.withRequest(request.newBuilder().data(fitted).build()).proceed() as? SuccessResult ?: chain.proceed()
    }
}

private fun cacheOf(megabytes: Int): MemoryCache = MemoryCache.Builder().maxSizeBytes(megabytes.toLong() shl 20).build()

/**
 * The app's one loader of pictures, with its cache on disk. It must be named before the first
 * picture is asked for, or Coil makes one of its own and later refuses this one: on Android the
 * player or the media controls can be the first (the system brings them back without the app's
 * main page), so the process names it when it starts.
 */
fun pictureLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
        // Short: a picture that is there is not to be waited for.
        .apply { if (Platform.current.weak) crossfade(false) else crossfade(80) }
        // (Coil's own four at a time would be all of a slow processor.)
        .apply { if (Platform.current.weak) decoderCoroutineContext(ioDispatcher.limitedParallelism(2)) }
        .memoryCache {
            val most = Platform.current.pictureMemory
            // Some 60 posters, and three stills: the one that is there, the one before and the next.
            if (most == null && Platform.current.weak) SplitMemoryCache(small = cacheOf(20), large = cacheOf(22))
            // A quarter of what the app may use: Home's posters are still there after a few titles were looked at.
            else MemoryCache.Builder().apply { if (most != null) maxSizeBytes(most) else maxSizePercent(context, 0.25) }.build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(Platform.current.imageCacheDir.toPath().resolve("posters"))
                .maxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .components {
            add(NoFadeFromDisk)
            add(Fitted)
            Platform.current.setUpPictures(this)
        }
        .build()
