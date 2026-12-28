package dev.streamdl.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import coil3.Image
import coil3.compose.AsyncImagePainter
import coil3.decode.DataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Nothing shines through it. False also where that is not known. */
internal expect fun Image.isOpaque(): Boolean

/**
 * Whether a picture hides what it stands on, which is not painted then: under each poster of a television there are two
 * grounds as large as it is, and the graphics chip painted all three in every frame. For a picture that fills its place.
 * [dimmed]: its place is half seen through at the moment, and with it what is under the picture.
 */
@Stable
class Cover internal constructor(private val scope: CoroutineScope, private val fade: suspend () -> Unit = { delay(COVERED_MS) }, private val dimmed: () -> Boolean) {
    private enum class Picture { None, FadesIn, Whole }

    private var picture by mutableStateOf(Picture.None)
    private var fading: Job? = null

    /** The ground has to be painted. Only asked while painting it: the fade begins when the picture is drawn for the first time, and in a tile made ahead of its row that is long after it came. */
    internal fun showsGround(): Boolean {
        if (picture == Picture.FadesIn && fading == null) fading = scope.launch {
            fade()
            picture = Picture.Whole
        }
        return picture != Picture.Whole || dimmed()
    }

    /** What has become of the picture. (Coil fades in all but those from memory.) */
    internal fun follow(state: AsyncImagePainter.State) =
        if (state is AsyncImagePainter.State.Success && state.result.image.isOpaque()) comes(fades = state.result.dataSource != DataSource.MEMORY_CACHE) else goes()

    internal fun comes(fades: Boolean) {
        goes()
        picture = if (fades) Picture.FadesIn else Picture.Whole
    }

    internal fun goes() {
        fading?.cancel()
        fading = null
        picture = Picture.None
    }
}

/** For the picture at the address [source]. */
@Composable
internal fun rememberCover(source: String?, dimmed: () -> Boolean): Cover {
    val scope = rememberCoroutineScope()
    val isDimmed by rememberUpdatedState(dimmed)
    return remember(source) { Cover(scope) { isDimmed() } }
}
