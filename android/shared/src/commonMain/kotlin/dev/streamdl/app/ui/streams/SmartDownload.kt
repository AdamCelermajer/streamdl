package dev.streamdl.app.ui.streams

import androidx.compose.ui.text.intl.Locale
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.MetaSnapshot
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.core.ioDispatcher
import dev.streamdl.app.core.newRequestId
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.monotonicMillis
import dev.streamdl.app.player.isLanguage
import dev.streamdl.app.player.languageName
import dev.streamdl.app.player.subtitleLanguages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Settings > Smart download: what the download button of an episode or a movie may pick. */
data class SmartPrefs(
    /** The largest file for one episode and for a movie, in GB; 0: any size. */
    val episodeGb: Int = 2,
    val movieGb: Int = 3,
    /** 720, 1080 or 2160. */
    val maxHeight: Int = 2160,
    /** The languages of the subtitles saved with every download ("ro", "en"), the most wanted first; empty: none are saved. */
    val subtitles: List<String> = listOf("en"),
) {
    /** What to look for, for one video. [runtime]: as the title's details have it ("45 min"). */
    fun wishFor(video: MetaSnapshot, runtime: String?, deviceLanguage: String = Locale.current.language): SmartWish {
        val movie = video.season == null && video.episode == null
        val gb = if (movie) movieGb else episodeGb
        return SmartWish(
            title = video.name, movie = movie,
            limitBytes = if (gb > 0) gb * GB else null,
            maxHeight = maxHeight, minutes = runtimeMinutes(runtime),
            languages = setOf("en", deviceLanguage.lowercase()), subtitles = subtitles,
        )
    }

    companion object {
        val EPISODE_CHOICES = listOf(1, 2, 3, 5, 10, 0)
        val MOVIE_CHOICES = listOf(2, 3, 5, 10, 20, 0)
        val HEIGHT_CHOICES = listOf(720, 1080, 2160)
    }
}

/** Keeps [SmartPrefs] in the app's preferences. A value that is not one of the choices counts as not set. */
class SmartPrefsStore(private val store: KeyValueStore) {
    fun load(): SmartPrefs {
        val usual = SmartPrefs()
        fun number(key: String, choices: List<Int>, default: Int) = store.getString(key)?.toIntOrNull()?.takeIf { it in choices } ?: default
        return SmartPrefs(
            episodeGb = number(KEY_EPISODE, SmartPrefs.EPISODE_CHOICES, usual.episodeGb),
            movieGb = number(KEY_MOVIE, SmartPrefs.MOVIE_CHOICES, usual.movieGb),
            maxHeight = number(KEY_HEIGHT, SmartPrefs.HEIGHT_CHOICES, usual.maxHeight),
            subtitles = store.getString(KEY_SUBTITLES)?.split(',')?.filter { it in subtitleLanguages } ?: usual.subtitles,
        )
    }

    fun save(prefs: SmartPrefs) {
        store.putString(KEY_EPISODE, prefs.episodeGb.toString())
        store.putString(KEY_MOVIE, prefs.movieGb.toString())
        store.putString(KEY_HEIGHT, prefs.maxHeight.toString())
        store.putString(KEY_SUBTITLES, prefs.subtitles.joinToString(","))
    }

    private companion object {
        const val KEY_EPISODE = "smart_episode_gb"
        const val KEY_MOVIE = "smart_movie_gb"
        const val KEY_HEIGHT = "smart_max_height"
        const val KEY_SUBTITLES = "smart_subtitles"
    }
}

/** What is said when a language of [wanted] is not among those of the subtitles [saved] with [video]. Null: they are all there. */
internal fun missingSubtitles(wanted: List<String>, saved: List<String>, video: String): String? {
    val (there, missing) = wanted.partition { language -> saved.any { isLanguage(it, language) } }
    fun names(languages: List<String>) = languages.mapNotNull(::languageName).joinToString(" or ")
    return when {
        missing.isEmpty() -> null
        there.isEmpty() -> "No ${if (missing.size > 2) "" else names(missing) + " "}subtitles found for $video"
        else -> "Only ${there.mapNotNull(::languageName).joinToString(" and ")} subtitles found for $video"
    }
}

/**
 * Every stream the addons have for [video]. Waits until all have answered, but no longer than
 * [GRACE_MS] after the first stream that is [acceptable]: one slow addon does not hold up a
 * download that is found. Nor does it wait any longer once there are [enough].
 */
internal suspend fun gatherStreams(
    core: StreamCore, video: MetaSnapshot, enough: (List<StreamItem>) -> Boolean = { false }, acceptable: (StreamItem) -> Boolean,
): List<StreamItem> {
    val id = newRequestId()
    val found = ArrayList<StreamItem>()
    var finished = false
    try {
        coroutineScope {
            val answers = Channel<CoreEvent>(Channel.UNLIMITED)
            val listening = launch {
                core.events
                    .onSubscription { withContext(ioDispatcher) { core.requestStreams(id, video.kind, video.metaId, video.videoId) } }
                    .collect { event ->
                        if ((event is CoreEvent.StreamsLoaded && event.requestId == id) || (event is CoreEvent.StreamsFinished && event.requestId == id)) {
                            answers.send(event)
                        }
                    }
            }
            var until = monotonicMillis() + LIMIT_MS
            var hasOne = false
            while (!finished) {
                val left = until - monotonicMillis()
                val event = (if (left > 0) withTimeoutOrNull(left) { answers.receive() } else null) ?: break
                if (event is CoreEvent.StreamsLoaded) {
                    found += event.group.streams
                    if (enough(found)) break
                    if (!hasOne && event.group.streams.any(acceptable)) {
                        hasOne = true
                        until = minOf(until, monotonicMillis() + GRACE_MS)
                    }
                } else {
                    finished = true
                }
            }
            listening.cancel()
        }
    } finally {
        // Also when this was cancelled: the addons need not go on.
        if (!finished) CoroutineScope(ioDispatcher).launch { runCatching { core.cancelStreams(id) } }
    }
    return found
}

/** As addons count: a file they call "1.9 GB" is under 2. */
internal const val GB = 1L shl 30

/** How long the other addons may still take once an acceptable stream is there. */
private const val GRACE_MS = 6_000L

/** The core gives each addon less than this; it only guards against an event that got lost. */
private const val LIMIT_MS = 60_000L
