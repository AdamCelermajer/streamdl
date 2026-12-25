package dev.streamdl.app.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import dev.streamdl.app.bridge.SubtitleTrack
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.live.LiveTitles
import dev.streamdl.app.platform.SharedPrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

// Android's half of [OtherPlayer]: the video in an intent for VLC, MX Player, mpv, Just Player, ...
// They share the names MX Player gave the extras (mx.j2inter.com/api, mpv-android's intent.html);
// VLC reads "title" and "position", and has names of its own for "from_start" and its answer.

/** The subtitle files that go along. [on]: the first one is shown at once. */
internal class OutsideSubtitles(val files: List<Uri>, val names: List<String>, val on: Boolean) {
    companion object {
        val NONE = OutsideSubtitles(emptyList(), emptyList(), false)
    }
}

/** What other apps are asked to open. [request]'s link can be signed, its headers can be keys: never log the intent. */
internal fun otherPlayerIntent(context: Context, request: PlayRequest, startMs: Long, subtitles: OutsideSubtitles): Intent {
    // For a downloaded file (and its saved subtitles) an address of its own, which only the app
    // that is started may read, and only this file.
    fun shared(uri: Uri): Uri = if (uri.scheme == "file") FileProvider.getUriForFile(context, "${context.packageName}.files", File(uri.path.orEmpty())) else uri
    val video = shared(if (request.url.startsWith("/")) Uri.fromFile(File(request.url)) else Uri.parse(request.url))
    val files = subtitles.files.map(::shared)
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(video, "video/*")
        putExtra("title", listOfNotNull(request.title, request.subtitle?.takeIf { it.isNotBlank() }).joinToString(" - "))
        putExtra("position", startMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        putExtra("from_start", startMs <= 0) // VLC: not where VLC itself was the last time
        putExtra("return_result", true)
        putExtra("secure_uri", true) // MX Player: the link is not kept in its history
        val headers = sanitizeHeaders(request.headers)
        if (headers.isNotEmpty()) putExtra("headers", headers.flatMap { listOf(it.first, it.second) }.toTypedArray())
        if (files.isNotEmpty()) {
            putExtra("subs", files.toTypedArray<Parcelable>())
            putExtra("subs.name", subtitles.names.toTypedArray())
            if (subtitles.on) putExtra("subs.enable", arrayOf<Parcelable>(files.first()))
        }
        val own = (listOf(video) + files).filter { it.scheme == "content" }
        if (own.isNotEmpty()) {
            // The permission goes with the data and with every entry of the clip data.
            clipData = ClipData.newRawUri(null, own.first()).apply { own.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/** Where the other app says it stopped; null: it does not say. The extras come from another app: anything can be in them. */
internal fun outsideStopOf(resultCode: Int, data: Intent?): OutsideStop? {
    if (resultCode != Activity.RESULT_OK || data == null) return null
    return runCatching {
        val extras = data.extras ?: Bundle.EMPTY
        @Suppress("DEPRECATION") // an Int or a Long, as the app likes it
        fun number(vararg names: String): Long? = names.firstNotNullOfOrNull { (extras.get(it) as? Number)?.toLong() }
        val position = number("extra_position", "position")
        outsideStop(
            positionMs = position,
            durationMs = number("extra_duration", "duration"),
            saysEnded = extras.getString("end_by") == "playback_completion" || (data.action == MPV_RESULT && position == null),
        )
    }.getOrNull()
}

private const val MPV_RESULT = "is.xyz.mpv.MPVActivity.result"

/**
 * Lies unseen under the other app and waits for its answer. An activity of its own, not a part of
 * the main one: it is made again with its request when the system has closed the app meanwhile.
 */
class OtherPlayerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the other app is open, its answer comes
        val request = request() ?: return finish()
        val subtitles = OutsideSubtitles(
            IntentCompat.getParcelableArrayListExtra(intent, EXTRA_SUBTITLES, Uri::class.java).orEmpty(),
            intent.getStringArrayListExtra(EXTRA_SUBTITLE_NAMES).orEmpty(),
            intent.getBooleanExtra(EXTRA_SUBTITLES_ON, false),
        )
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(otherPlayerIntent(this, request, intent.getLongExtra(PlayerIntents.EXTRA_START_MS, 0), subtitles), 1)
        } catch (e: ActivityNotFoundException) {
            finish()
        } catch (e: SecurityException) {
            finish()
        }
    }

    @Deprecated("The plain Activity's own way")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val request = request()
        val stop = outsideStopOf(resultCode, data)
            ?.takeIf { request != null && hasPlace(request.kind, it, seenLive = LiveTitles.shared.isLive(request.metaId)) }
        if (request != null && stop != null) {
            AppStartup.appScope.launch {
                try {
                    OtherPlayer.stopped(request, stop)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.w("StreamDL", "other player: its position was not kept (${t.javaClass.simpleName})")
                }
            }
        }
        finish()
    }

    private fun request(): PlayRequest? = playRequestFromBundle(intent.getBundleExtra(PlayerIntents.EXTRA_REQUEST), PlayerIntents.streamOf(intent))

    companion object {
        private const val EXTRA_SUBTITLES = "dev.streamdl.app.player.SUBTITLES"
        private const val EXTRA_SUBTITLE_NAMES = "dev.streamdl.app.player.SUBTITLE_NAMES"
        private const val EXTRA_SUBTITLES_ON = "dev.streamdl.app.player.SUBTITLES_ON"

        /** The subtitle addons were asked when the streams were: most often this waits for nothing. */
        private const val SUBTITLES_WAIT_MS = 2_000L

        /** Returns what went wrong, in words, or null (also when the app was left meanwhile). */
        suspend fun open(request: PlayRequest, startMs: Long): String? {
            val context = AppStartup.resumedActivity ?: return null
            val subtitles = subtitlesFor(context, request)
            val asked = try {
                otherPlayerIntent(context, request, startMs, subtitles)
            } catch (e: IllegalArgumentException) {
                return "This file cannot be opened in another app"
            }
            if (asked.resolveActivity(context.packageManager) == null) return "No other video player is installed"
            // Left while the subtitles were waited for: nothing may open from the background.
            val front = AppStartup.resumedActivity ?: return null
            front.startActivity(
                PlayerIntents.intent(front, request, startMs).setClass(front, OtherPlayerActivity::class.java)
                    .putParcelableArrayListExtra(EXTRA_SUBTITLES, ArrayList(subtitles.files))
                    .putStringArrayListExtra(EXTRA_SUBTITLE_NAMES, ArrayList(subtitles.names))
                    .putExtra(EXTRA_SUBTITLES_ON, subtitles.on),
            )
            PlayerActivity.closeCurrent()
            return null
        }

        /** The same files, in the same order, as the app's own player gets. */
        @OptIn(UnstableApi::class)
        private suspend fun subtitlesFor(context: Context, request: PlayRequest): OutsideSubtitles {
            val saved: List<SubtitleTrack> = if (!request.url.startsWith("/")) emptyList() else withContext(Dispatchers.IO) {
                runCatching { CoreProvider.get().savedSubtitles(request.metaId, request.videoId) }.getOrDefault(emptyList())
            }
            val found = AddonSubtitles.request(request.kind, request.videoId)?.let { withTimeoutOrNull(SUBTITLES_WAIT_MS) { it.await() } }.orEmpty()
            val chosen = PlayerPrefs(SharedPrefsStore(context, "player")).subtitleLanguage
            val preferred = (listOfNotNull(chosen?.takeIf { it.isNotEmpty() }) + deviceLanguages(context)).map(Util::normalizeLanguageCode)
            val files = addonSubtitles(found, preferred, saved, request.stream?.subtitles.orEmpty())
            if (files.isEmpty()) return OutsideSubtitles.NONE
            return OutsideSubtitles(
                files = files.map { it.uri },
                names = files.map { listOfNotNull(it.language, it.label).joinToString(" · ") },
                on = chosen != "" && files.first().language in preferred, // "": the user turned subtitles off
            )
        }
    }
}
