package dev.streamdl.app.ui.home

import dev.streamdl.app.bridge.LibraryItem
import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.live.Kinds
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.ui.OfflineFile
import dev.streamdl.app.ui.common.episodeCode
import dev.streamdl.app.ui.detail.offlineRequest
import dev.streamdl.app.ui.streams.StreamsTarget

// "Continue watching" with one click, where it plays at once (a computer).

/** What a click on a title in progress does. */
internal sealed interface GoOn {
    /** Plays the download. */
    class File(val request: PlayRequest) : GoOn

    /** Plays the stream of last time (`StreamsViewModel.resume`). */
    class Stream(val target: StreamsTarget) : GoOn

    /** It did not stop anywhere in a video (it is here for its new episodes): its page opens. */
    data object Page : GoOn

    data object Offline : GoOn
}

/** The video [LibraryItem] stopped in; null: in none. */
internal val LibraryItem.stoppedIn: String? get() = if (positionMs <= 0) null else videoId ?: id.takeIf { kind == "movie" }

/** [file]: of the video it stopped in, when that is downloaded. [episode]: that one's title, if it is known. */
internal fun goOn(item: LibraryItem, file: OfflineFile?, online: Boolean, episode: String? = null): GoOn {
    val videoId = item.stoppedIn ?: return GoOn.Page
    val target = StreamsTarget(
        title = item.name,
        subtitle = listOfNotNull(episodeCode(item.season, item.episode), episode).joinToString(" - ").ifEmpty { null },
        snapshot = MetaSnapshot(
            metaId = item.id, kind = item.kind, name = item.name, year = null, poster = item.poster, background = null, description = null,
            videoId = videoId, season = item.season, episode = item.episode, episodeTitle = episode, episodeOverview = null, episodeThumbnail = null,
        ),
    )
    return when {
        file != null -> GoOn.File(offlineRequest(target, file).copy(orStreams = true))
        online -> GoOn.Stream(target)
        else -> GoOn.Offline
    }
}

/** What the wide card of a title in progress shows of it. [pictures]: the best first, each for when the one before cannot be had. */
internal data class CardLook(val pictures: List<String>, val episode: String?)

/** [meta]: null when nothing more is known than the library says. */
internal fun cardLook(item: LibraryItem, meta: MetaDetail?): CardLook {
    val video = meta?.videos?.firstOrNull { it.id == item.stoppedIn }?.takeIf { item.season != null }
    return CardLook(listOfNotNull(video?.thumbnail, meta?.background, item.poster).filter { it.isNotBlank() }.distinct(), video?.title?.takeIf { it.isNotBlank() })
}

/** Its card shows more than the library knows: channels and stations have nothing but their logo. */
internal val LibraryItem.hasScenes: Boolean get() = !Kinds.hasLogo(kind)

/** How wide things in a row are, in pixels, for whole ones to fill [room]: at least [least], [gap] apart. */
internal fun cellWidth(room: Int, least: Int, gap: Int): Int {
    val count = ((room + gap) / (least + gap)).coerceAtLeast(1)
    return ((room - (count - 1) * gap) / count).coerceAtLeast(1)
}
