package dev.streamdl.app.live

import dev.streamdl.app.bridge.MetaDetail
import dev.streamdl.app.bridge.Video
import dev.streamdl.app.player.releasedAt
import kotlin.time.Instant

// The page of a channel or a station: one button that starts it, nothing of films and episodes.

/** What is on, out of the programme some channels have in their list of videos. */
data class OnNow(val title: String, /** What follows. */ val next: String?)

/**
 * Whether the page is one of a channel or a station, not of a film or a series.
 *
 * [seenLive]: it was played before and it was live. For the types that are on air as a rule
 * this is so unless there is a list of videos to choose from; "channel" is as often a YouTube
 * channel, so it has to have at most one. A list whose dates run into the future is no list to
 * choose from but a programme.
 */
fun MetaDetail.isChannelPage(seenLive: Boolean, now: Instant): Boolean {
    val one = videos.size <= 1 && videos.none { it.season != null || it.episode != null }
    return when {
        Kinds.isOnAir(kind) -> one || isProgramme(videos, now)
        Kinds.isChannel(kind) -> one
        else -> one && seenLive
    }
}

private fun isProgramme(videos: List<Video>, now: Instant): Boolean =
    videos.isNotEmpty() && videos.all { it.season == null && releasedAt(it.released) != null } && videos.any { releasedAt(it.released)!! > now }

/** The video a channel's button plays: its own, its only one, or (a channel with a programme) the channel itself. */
fun MetaDetail.channelVideoId(): String = defaultVideoId ?: videos.singleOrNull()?.id ?: id

/** What is on [now], if the channel has a programme. */
fun MetaDetail.onNow(now: Instant): OnNow? {
    if (!isProgramme(videos, now)) return null
    val list = videos.map { it to releasedAt(it.released)!! }.sortedBy { it.second }
    val current = list.lastOrNull { it.second <= now } ?: return null
    return OnNow(current.first.title, list.firstOrNull { it.second > now }?.first?.title)
}
