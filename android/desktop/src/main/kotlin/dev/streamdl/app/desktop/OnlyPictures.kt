package dev.streamdl.app.desktop

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import java.io.File

/**
 * The address of a picture comes from an addon. Only the web is asked for it, and only files on this
 * computer are opened: Windows would sign in to any server named in a path ("\\server\share\a.jpg").
 */
internal object OnlyPictures : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult =
        if (allowed(chain.request.data)) chain.proceed() else ErrorResult(null, chain.request, IllegalArgumentException("not a picture of the app or the web"))

    fun allowed(data: Any): Boolean = when (data) {
        is String -> data.substringBefore(':', "").lowercase() in setOf("http", "https", "data")
        is File -> data.path.let { !it.startsWith("\\\\") && !it.startsWith("//") } || data.startsWith(Folders.data)
        else -> true
    }
}
