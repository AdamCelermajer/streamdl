package dev.streamdl.app.ui.tv

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.ui.common.ratio
import dev.streamdl.app.ui.common.showsAsText
import dev.streamdl.app.ui.home.HomeBoard
import kotlin.concurrent.Volatile
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** The picture of a tile: where it can come from, the best first, and how large it is there. */
internal class TilePicture(val sources: List<String>, val width: Dp, val ratio: Float) {
    /** In pixels, as the tile itself is laid out: of another size the picture would be made twice. */
    fun size(density: Density): Pair<Int, Int> = with(density) { width.roundToPx() }.let { it to (it / ratio).roundToInt() }
}

/** What [TvHome] begins with: the title that has the screen, and the pictures of the first row that are seen. */
internal class FirstPage(val front: Front?, val row: List<TilePicture>)

private const val PAGE = 960f

/** So many tiles of this width, [gap] apart, are seen of a row. */
private fun seen(width: Dp, gap: Dp): Int = ceil((PAGE - TvSide.value) / (width + gap).value).toInt()

/** The same titles, in the same order, as [TvHome] and [TitleRow] put them. (A channel finds its logo itself: that is small.) */
internal fun firstPage(going: List<LibraryItem>, rows: List<CatalogRow>): FirstPage {
    if (going.isNotEmpty()) {
        val known = rows.flatMap { it.items }.associateBy { it.id }
        val seen = going.take(seen(WideWidth, TileGap)).map { it to it.front(known[it.id]) }
        return FirstPage(seen.first().second, seen.filter { !it.second.onAir }.map { (item, front) -> TilePicture(listOfNotNull(item.episodeStill(), front.still, front.poster).distinct(), WideWidth, 16f / 9) })
    }
    val items = rows.firstOrNull()?.items.orEmpty()
    val row = items.take(seen(PosterWidth, 14.dp)).filter { !Kinds.hasLogo(it.kind) && !it.showsAsText() }.map { item ->
        val width = when (item.posterShape) {
            PosterShape.LANDSCAPE -> WideWidth
            PosterShape.SQUARE -> ChannelWidth
            PosterShape.POSTER -> PosterWidth
        }
        TilePicture(listOfNotNull(item.poster), width, item.posterShape.ratio())
    }
    return FirstPage(items.firstOrNull()?.front(), row)
}

/**
 * The pictures of Home's first moment. They are asked for while the lamp goes on ([StartScene]) and nothing of the page is
 * composed yet: when the window opens they are there.
 */
object FirstPictures {
    /** Those of the first row are on their way. */
    @Volatile
    internal var row: Job? = null
        private set

    @Volatile
    private var first: Pair<String, Job>? = null

    /** This [still] is on its way already: whoever waits for it does not have it made a second time. */
    internal fun coming(still: String): Job? = first?.takeIf { it.first == still }?.second

    /** [saved]: the rows Home had the last time. Returns when all of them are there, or are not to be had. */
    suspend fun load(context: PlatformContext, going: List<LibraryItem>, saved: List<HomeRow>, density: Density): Unit = coroutineScope {
        val page = firstPage(going, HomeBoard().apply { seed(saved) }.rows)
        val loader = SingletonImageLoader.get(context)
        val front = page.front
        // (What was found in pictures belongs to the main thread.)
        if (front != null) launch(Dispatchers.Main) { cardOf(front) }
        val still = front?.still?.takeIf { !front.onAir }?.let { source -> launch { loader.execute(stillRequest(context, source, density)) }.also { first = source to it } }
        row = launch {
            page.row.map { tile ->
                launch {
                    // (The small one of the same picture would take the place of the large one.)
                    if (front?.still in tile.sources) still?.join()
                    val (width, height) = tile.size(density)
                    tile.sources.firstOrNull { loader.execute(ImageRequest.Builder(context).data(imageModel(it)).size(width, height).scale(Scale.FILL).precision(Precision.INEXACT).build()) is SuccessResult }
                }
            }.joinAll()
        }
    }
}
