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
 * are no longer used only when it cleans up everything: a long list of posters took a gigabyte. So it is asked to after every
 * [ENOUGH] of new ones, as soon as no more come (it stops the screens for a few hundredths of a second), or at last at twice that.
 */
internal object SpentPictures : Interceptor {
    private const val ENOUGH = 96L shl 20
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
            if (made < 2 * ENOUGH) delay(700)
            made = 0
            System.gc()
        }
    }
}
