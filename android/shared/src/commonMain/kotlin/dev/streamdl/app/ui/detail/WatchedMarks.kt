package dev.streamdl.app.ui.detail

import dev.streamdl.app.ui.desk.atMouse
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.player.releasedAt
import dev.streamdl.app.ui.common.DropdownMenuItem
import dev.streamdl.app.ui.common.Menu
import dev.streamdl.app.ui.common.markIn
import dev.streamdl.app.ui.icons.CheckCircle
import dev.streamdl.app.ui.icons.CheckCircleOutline
import dev.streamdl.app.ui.icons.Icons
import dev.streamdl.app.ui.theme.Palette
import kotlin.time.Clock
import kotlin.time.Instant

/** One line of the menu at an episode's check: what it says, and the episodes it changes. */
data class MarkChoice(val label: String, val videos: List<Video>, val watched: Boolean)

private fun Video.isOut(now: Instant) = releasedAt(released).let { it == null || it <= now }

/** The episodes before [video] that are out and not watched; specials are left alone, and so are they before one. */
internal fun missedBefore(videos: List<Video>, video: Video, now: Instant): List<Video> {
    if (video.season == 0) return emptyList()
    val regular = videos.filter { it.season != 0 }
    return regular.take(regular.indexOfFirst { it.id == video.id }.coerceAtLeast(0)).filter { !it.watched && it.isOut(now) }
}

/**
 * What can be marked from [video]'s check: the episode itself, all up to it if some before it are
 * not watched, and its whole season. Only what is out is marked as watched.
 */
fun markChoices(videos: List<Video>, video: Video, now: Instant): List<MarkChoice> {
    val watched = !video.watched
    val out = ArrayList<MarkChoice>()
    out += MarkChoice(if (watched) "Mark as watched" else "Mark as not watched", listOf(video), watched)
    if (watched) {
        val before = missedBefore(videos, video, now)
        if (before.isNotEmpty()) out += MarkChoice("Mark all up to here", before + video, true)
    }
    val season = videos.filter { it.season == video.season }
    if (video.season != null && season.size > 1) {
        val name = if (video.season == 0) "the specials" else "season ${video.season}"
        val open = season.filter { !it.watched && it.isOut(now) }
        val done = season.filter { it.watched }
        // Says the same as a line above: not twice.
        if (open.isNotEmpty()) {
            if (out.none { it.watched && it.videos.map(Video::id) == open.map(Video::id) }) out += MarkChoice("Mark $name as watched", open, true)
        } else if (done.size > 1) {
            out += MarkChoice("Mark $name as not watched", done, false)
        }
    }
    return out
}

/**
 * The menu of the checks of a list: one for the page, as only one is open at a time. The row it was
 * asked at last shows it ([WatchedCheck]). [all]: the episodes of the series as they are now.
 */
@Stable
class MarkMenu(private val all: () -> List<Video>, private val onMark: (List<Video>, Boolean) -> Unit) {
    internal var videoId by mutableStateOf<String?>(null)
        private set
    internal var open by mutableStateOf(false)
        private set

    // Both stay while the menu closes.
    internal var choices by mutableStateOf(emptyList<MarkChoice>())
        private set
    internal var mouse by mutableStateOf<Offset?>(null)
        private set

    /** Opens the choices of [video]'s check, at the mouse if that asked for them. */
    internal fun ask(video: Video, mouse: Offset? = null) {
        this.mouse = mouse
        choices = markChoices(all(), video, Clock.System.now())
        videoId = video.id
        open = true
    }

    internal fun tap(video: Video) {
        if (!video.watched && missedBefore(all(), video, Clock.System.now()).isNotEmpty()) ask(video)
        else onMark(listOf(video), !video.watched)
    }

    internal fun choose(choice: MarkChoice) {
        close()
        onMark(choice.videos, choice.watched)
    }

    internal fun close() {
        open = false
    }

    internal fun gone(videoId: String) {
        if (this.videoId == videoId) close()
    }
}

/** What a check looks like, drawn once for all rows. */
@Immutable
class MarkIcons(val watched: Painter, val not: Painter)

@Composable
fun rememberMarkIcons(): MarkIcons {
    val watched = rememberVectorPainter(Icons.Rounded.CheckCircle)
    val not = rememberVectorPainter(Icons.Rounded.CheckCircleOutline)
    return remember(watched, not) { MarkIcons(watched, not) }
}

/**
 * An episode's check. A tap marks it or takes the mark off; when episodes before it are not
 * watched the tap asks how far. A long press always shows the choices.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WatchedCheck(video: Video, menu: MarkMenu, icons: MarkIcons) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            role = Role.Button,
            onLongClickLabel = "More choices",
            onLongClick = { menu.ask(video) },
            onClick = { menu.tap(video) },
        ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (video.watched) icons.watched else icons.not,
            contentDescription = if (video.watched) "Watched. Mark as not watched" else "Mark as watched",
            tint = if (video.watched) Palette.Amber else Palette.TextFaint,
        )
        if (menu.videoId == video.id) {
            // Not open again when the row comes back.
            DisposableEffect(video.id) { onDispose { menu.gone(video.id) } }
            Box(Modifier.align(Alignment.TopStart).atMouse(menu.mouse)) {
                Menu(expanded = menu.open, onDismiss = menu::close) {
                    menu.choices.forEach { choice -> DropdownMenuItem(text = { Text(choice.label) }, onClick = { menu.choose(choice) }) }
                }
            }
        }
    }
}
