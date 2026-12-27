package dev.streamdl.app.desktop

import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The pixels of a picture are not in Java's own memory. Java does not see how much they take, and frees those of pictures that
 * are no longer used only when it cleans up everything: a long list of posters took a gigabyte. So it is asked to after
 * [ENOUGH] of new ones, once no more come: it stops the screens for a moment. With [TOO_MUCH] it does not wait for that.
 */
internal object SpentPictures : Interceptor {
    private val ENOUGH = (if (Memory.isShort) 96L else 256L) shl 20
    private const val TOO_MUCH = 512L shl 20
    @Volatile
    private var made = 0L
    private var waiting: Job? = null

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val result = chain.proceed()
        if (result is SuccessResult && result.dataSource != DataSource.MEMORY_CACHE) add(result.image.size)
        return result
    }

    @Synchronized
    private fun add(bytes: Long) {
        made += bytes
        if (made < ENOUGH) return
        waiting?.cancel()
        waiting = appScope.launch(Dispatchers.IO) {
            if (made < TOO_MUCH) delay(700)
            made = 0
            System.gc()
        }
    }
}
