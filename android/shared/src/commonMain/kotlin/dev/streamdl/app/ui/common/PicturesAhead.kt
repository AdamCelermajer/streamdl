package dev.streamdl.app.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridDefaults
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.ui.desk.posterDp
import dev.streamdl.app.ui.home.featuredOf
import kotlinx.coroutines.withContext

// Pictures that are fetched before they are looked at.

/** A screen of what comes next, and half a one of what was there: a picture is asked for when its place is made. */
private val Ahead = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f)

/** What a list of pictures keeps ready beside what is seen. */
@Composable
fun picturesAhead(state: LazyListState): LazyLayoutCacheWindow = if (Platform.current.picturesAhead) Ahead else LazyListDefaults.cacheWindow(state)

@Composable
fun picturesAhead(state: LazyGridState): LazyLayoutCacheWindow = if (Platform.current.picturesAhead) Ahead else LazyGridDefaults.cacheWindow(state)

private val OwnStill = Regex("/background/(medium|large)/(?=[^/]+/img$)")
private val SizedStill = Regex("/t/p/(original|w1280|w780)/(?=[^/]+\\.jpg$)")

/** The address of a large picture in small, a twentieth of the bytes. Null: there is none that is known. */
internal fun smallOf(source: String): String? = when {
    OwnStill.containsMatchIn(source) -> source.replace(OwnStill, "/background/small/")
    SizedStill.containsMatchIn(source) -> source.replace(SizedStill, "/t/p/w300/")
    else -> null
}

internal fun isInMemory(context: PlatformContext, source: String): Boolean = SingletonImageLoader.get(context).memoryCache?.let { kept -> inEachWidth(source).any { kept[MemoryCache.Key(it)] != null } } == true

/** A picture for a place of [width] pixels: under the address it is asked for there. */
internal fun isInMemory(context: PlatformContext, source: String, width: Int): Boolean =
    SingletonImageLoader.get(context).memoryCache?.let { kept -> listOfNotNull(fitted(source, width), source).any { kept[MemoryCache.Key(it)] != null } } == true

internal suspend fun isOnDevice(context: PlatformContext, source: String): Boolean =
    withContext(ioDispatcher) { SingletonImageLoader.get(context).diskCache?.let { kept -> inEachWidth(source).any { kept.openSnapshot(it)?.close() != null } } == true }

/** Longer than a finger that scrolls stays in one place. */
private const val HELD_MS = 40L

/** While a finger is on a title: what its page shows first of its pictures. */
@Composable
fun Modifier.expectPictures(poster: String?, background: String?): Modifier {
    val context = LocalPlatformContext.current
    return pointerInput(poster, background) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var gone = false
            withTimeoutOrNull(HELD_MS) {
                waitForUpOrCancellation()
                gone = true
            }
            if (!gone) expectPictures(context, poster, background)
        }
    }
}

private fun expectPictures(context: PlatformContext, poster: String?, background: String?) {
    val loader = SingletonImageLoader.get(context)
    if (!poster.isNullOrBlank()) loader.enqueue(softRequest(context, poster))
    val small = background?.let(::smallOf) ?: return
    if (!isInMemory(context, background)) loader.enqueue(ImageRequest.Builder(context).data(small).build())
}

/** A picture just as a place of that size, which it fills, asks for it: it finds this one in memory then. */
internal fun pictureFor(context: PlatformContext, source: String, width: Int, height: Int): ImageRequest =
    ImageRequest.Builder(context).data(imageModel(source)).size(width, height).scale(Scale.FILL).precision(Precision.INEXACT).build()

/** So many places further than what is seen of a row. */
private const val AHEAD = 6

/**
 * The places of a row of [count] that are seen next when what is seen of it was [before] and is [now], the nearest first.
 * Without the very next one: the row makes that ready itself, and it has asked for its picture.
 */
internal fun nextIn(count: Int, before: IntRange, now: IntRange): List<Int> = when {
    before.isEmpty() || now.isEmpty() || before == now -> emptyList()
    now.first > before.first || now.last > before.last -> (now.last + 2..now.last + AHEAD).filter { it < count }
    else -> (now.first - 2 downTo now.first - AHEAD).filter { it >= 0 }
}

/** The pictures asked for ahead of a row of [count]. [ask] is given a place; null: it needs none. */
internal class AheadOfRow(private val count: Int, private val ask: (Int) -> Disposable?) {
    private val asked = HashMap<Int, Disposable>()
    private var before = IntRange.EMPTY

    /** A row that is only looked at asks for nothing, and one that turns drops what it has not come to. */
    fun sees(now: IntRange) {
        val next = nextIn(count, before, now)
        before = now
        asked.keys.filter { it !in next && it !in now.first - 1..now.last + 1 }.forEach { asked.remove(it)?.dispose() }
        for (at in next) if (at !in asked) ask(at)?.let { asked[at] = it }
    }

    fun dropAll() = asked.values.forEach { it.dispose() }
}

/**
 * For a [row] that runs past under a held key, a tile every 50 ms. It makes ready one tile ahead, so a picture had that long to
 * come, and one from the web began to fade in only when its tile was in sight: the row came in empty. [picture]: what the tile
 * at a place will ask for; null: nothing.
 */
@Composable
internal fun RowAhead(row: LazyListState, count: Int, picture: (Int) -> ImageRequest?) {
    val loader = SingletonImageLoader.get(LocalPlatformContext.current)
    val pictureAt by rememberUpdatedState(picture)
    LaunchedEffect(row, count) {
        val ahead = AheadOfRow(count) { at -> pictureAt(at)?.let(loader::enqueue) }
        try {
            snapshotFlow { row.layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) IntRange.EMPTY else it.first().index..it.last().index } }.collect(ahead::sees)
        } finally {
            ahead.dropAll()
        }
    }
}

/** The pictures Home begins with, for a screen [width] pixels wide: they are made while its rows are laid out. */
suspend fun loadFirstPictures(context: PlatformContext, rows: List<CatalogRow>, width: Int, density: Float) {
    val loader = SingletonImageLoader.get(context)
    fun load(source: String?, width: Int, height: Int) {
        if (source != null) loader.enqueue(pictureFor(context, source, width, height))
    }
    val wide = featuredOf(rows, null)?.background
    // (The large one would hold up the posters.)
    load(wide?.let(::smallOf)?.takeUnless { isOnDevice(context, wide) } ?: wide, width, width * 9 / 16)
    val poster = (posterDp(desk = false, window = 0) * density).toInt()
    rows.take(2).forEach { row -> row.items.take(4).forEach { load(it.poster, poster, poster * 3 / 2) } }
}
