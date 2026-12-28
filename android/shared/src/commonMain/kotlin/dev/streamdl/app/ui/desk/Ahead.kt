package dev.streamdl.app.ui.desk

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.MetaPreview
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.common.windowDp
import dev.streamdl.app.ui.discover.stillWidth
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// Pictures that will probably be needed next, asked for while there is time.

/** The mouse is not just on its way over a poster. */
private const val REST_MS = 80L

/** The rows of Home come one by one, and what is in sight goes first. */
private const val ROWS_MS = 400L
private const val ROWS = 10
private const val AT_ONCE = 4

private fun picture(context: PlatformContext, source: String, width: Int, height: Int) =
    ImageRequest.Builder(context).data(imageModel(source)).size(width, height).scale(Scale.FILL).precision(Precision.INEXACT)

/** The backdrop and the lettering of [item], shown while the mouse is over it: its page opens with them. Nothing for what is scrolled past. */
@Composable
internal fun ArtAhead(item: MetaPreview) {
    val context = LocalPlatformContext.current
    val window = LocalWindowInfo.current
    LaunchedEffect(item) {
        delay(REST_MS)
        snapshotFlow { DeskKeys.isScrolling }.first { !it }
        Ahead.ask(context, item, window.containerSize.width, window.containerSize.height)
    }
}

private object Ahead {
    private var asked = emptyList<Disposable>()

    /** As large as the window, which does for every place they are shown in. Only for one title at a time; a page that waits for the same picture goes on waiting. */
    fun ask(context: PlatformContext, item: MetaPreview, width: Int, height: Int) {
        asked.forEach { it.dispose() }
        asked = listOfNotNull(item.background, item.logo).filter { it.isNotBlank() }.map { source ->
            val request = picture(context, source, width, height)
            if (source == item.background) request.listener(onSuccess = { _, result -> Ground.learn(source, result.image.asPainter(context)) })
            SingletonImageLoader.get(context).enqueue(request.build())
        }
    }
}

/** The first posters of [rows], as many as are seen without moving a row: they are there when one scrolls down. */
@Composable
internal fun PostersAhead(rows: List<CatalogRow>) {
    val context = LocalPlatformContext.current
    val seen = (windowDp().width / posterWidth().value).toInt() + 1
    val poster = with(LocalDensity.current) { posterWidth().roundToPx() }
    val wide = with(LocalDensity.current) { stillWidth().roundToPx() }
    LaunchedEffect(rows, poster, seen) {
        delay(ROWS_MS)
        val loader = SingletonImageLoader.get(context)
        val wanted = rows.take(ROWS).flatMap { it.items.take(seen) }.filter { !it.poster.isNullOrBlank() }
        repeat(AT_ONCE) { first ->
            launch {
                for (i in first until wanted.size step AT_ONCE) {
                    val item = wanted[i]
                    val width = if (item.posterShape == PosterShape.LANDSCAPE) wide else poster
                    loader.execute(picture(context, item.poster.orEmpty(), width, (width / item.posterShape.ratio()).toInt() + 1).build())
                }
            }
        }
    }
}
