package dev.streamdl.app.desktop

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import java.io.File

/**
 * The address of a picture comes from an addon. Only the web is asked for it, and only files on this
 * computer are opened: Windows would sign in to any server named in a path ("\\server\share\a.jpg").
 */
internal object OnlyPictures : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult =
        if (allowed(chain.request.data)) chain.proceed().also(::note) else ErrorResult(null, chain.request, IllegalArgumentException("not a picture of the app or the web"))

    private var noted = !Times.on

    /** The first one that can be seen: the check of the finished app waits for it (packaging/smoke.py). */
    private fun note(result: ImageResult) {
        if (noted || result !is SuccessResult) return
        noted = true
        Times.mark("picture")
    }

    fun allowed(data: Any): Boolean = when (data) {
        is String -> data.substringBefore(':', "").lowercase() in setOf("http", "https", "data")
        is File -> data.path.let { !it.startsWith("\\\\") && !it.startsWith("//") } || data.startsWith(Folders.data)
        else -> true
    }
}
