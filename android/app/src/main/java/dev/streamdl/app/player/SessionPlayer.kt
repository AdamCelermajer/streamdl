package dev.streamdl.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.Chapter as MediaChapter
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The player as the media session shows it to a headset, the system's media controls and the
 * picture-in-picture window. ExoPlayer has one video and knows of no next one; this one has a
 * "next" command while there is a next episode ([hasNext]) and passes it on to [onNext].
 */
@OptIn(UnstableApi::class)
internal class SessionPlayer(player: Player, hasNext: Boolean, private val onNext: () -> Unit) : ForwardingSimpleBasePlayer(player) {
    var hasNext: Boolean = hasNext
        set(value) {
            if (field == value) return
            field = value
            invalidateState()
        }

    override fun getState(): State {
        val state = super.getState()
        if (!hasNext) return state
        val commands = state.availableCommands.buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .build()
        return state.buildUpon().setAvailableCommands(commands).build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val next = seekCommand == Player.COMMAND_SEEK_TO_NEXT || seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
        if (!hasNext || !next) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        onNext()
        return Futures.immediateVoidFuture()
    }
}

/** The chapters of the file, which the player keeps with its tracks (MKV, MP4). */
@OptIn(UnstableApi::class)
internal fun chaptersOf(tracks: Tracks): List<Chapter> {
    val found = LinkedHashSet<Chapter>()
    for (group in tracks.groups) {
        for (i in 0 until group.length) {
            val metadata = group.getTrackFormat(i).metadata ?: continue
            for (k in 0 until metadata.length()) {
                val chapter = metadata.get(k) as? MediaChapter ?: continue
                if (chapter.isHidden || chapter.startTimeMs == C.TIME_UNSET) continue
                found += Chapter(chapter.startTimeMs, chapter.title?.value)
            }
        }
    }
    return found.toList()
}
