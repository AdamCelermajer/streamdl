package dev.streamdl.app.ui.desk

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.common.windowDp

// How large things are. By touch always the same; on a computer the eye is further away and the
// window can be anything from a narrow strip to the whole of a large screen.

/** The bar with the places at the side. */
internal val SideWidth = 84.dp

/** The bar with the search. */
internal val TopHeight = 56.dp

/** A page with one list: wider than this its rows are hard to read across. */
val ListWidth = 960.dp

/** From here on there is room for two things beside each other. */
private const val WIDE = 1000

internal fun posterDp(desk: Boolean, window: Int): Int = when {
    !desk -> 116
    window < 700 -> 124
    window < 1600 -> 150
    else -> 172
}

/** A poster in a row. */
@Composable
fun posterWidth(): Dp = posterDp(LocalDesk.current != null, windowDp().width).dp

/** Something in a row that is [touch] wide by touch, in the measure of the posters. */
@Composable
fun rowWidth(touch: Dp): Dp = if (LocalDesk.current == null) touch else touch * (posterWidth() / 116.dp)

/** The columns of a page full of posters. */
@Composable
fun posterCells(): GridCells = GridCells.Adaptive(if (LocalDesk.current == null) 108.dp else posterWidth() - 10.dp)

/** A computer's window with room beside the page's main part. */
@Composable
fun isWideDesk(): Boolean = LocalDesk.current != null && windowDp().width >= WIDE

/** What is free at each side of a page that is not to be wider than [most]. */
@Composable
fun sideRoom(most: Dp): Dp {
    if (LocalDesk.current == null) return 0.dp
    val window = windowDp()
    return ((window.width.dp - SideWidth - most) / 2).coerceAtLeast(0.dp)
}
