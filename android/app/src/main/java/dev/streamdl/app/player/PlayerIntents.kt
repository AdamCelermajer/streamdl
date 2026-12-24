package dev.streamdl.app.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.listen.Listen
import java.util.concurrent.atomic.AtomicLong

// The Android side of PlayerLauncher (the shared one is in :shared): a PlayRequest in an intent
// for PlayerActivity.

internal fun PlayRequest.toBundle(): Bundle = Bundle().apply {
    putString("url", url)
    putBundle("headers", Bundle().apply { headers.forEach { (name, value) -> putString(name, value) } })
    putString("title", title)
    putString("subtitle", subtitle)
    putString("kind", kind)
    putString("metaId", metaId)
    putString("videoId", videoId)
    putString("poster", poster)
    season?.let { putInt("season", it) }
    episode?.let { putInt("episode", it) }
}

/** [stream] is not in the bundle: see [PlayerIntents.streamOf]. */
internal fun playRequestFromBundle(bundle: Bundle?, stream: StreamItem? = null): PlayRequest? {
    bundle ?: return null
    // (No link yet, and the stream it comes from is gone with the process: nothing to play.)
    val url = bundle.getString("url").orEmpty().takeIf { it.isNotBlank() || stream != null } ?: return null
    val headers = bundle.getBundle("headers")?.let { h ->
        h.keySet().mapNotNull { name -> h.getString(name)?.let { name to it } }.toMap()
    }.orEmpty()
    return PlayRequest(
        url = url,
        headers = headers,
        title = bundle.getString("title").orEmpty(),
        subtitle = bundle.getString("subtitle"),
        kind = bundle.getString("kind").orEmpty(),
        metaId = bundle.getString("metaId").orEmpty(),
        videoId = bundle.getString("videoId").orEmpty(),
        poster = bundle.getString("poster"),
        season = if (bundle.containsKey("season")) bundle.getInt("season") else null,
        episode = if (bundle.containsKey("episode")) bundle.getInt("episode") else null,
        stream = stream,
    )
}

/** Intents of the player activity (Android's half of [PlayerLauncher.play]). */
object PlayerIntents {
    internal const val EXTRA_REQUEST = "dev.streamdl.app.player.REQUEST"

    /** Long extra: which entry of [streams] belongs to the request. */
    internal const val EXTRA_STREAM_TOKEN = "dev.streamdl.app.player.STREAM_TOKEN"

    /** Long extra: start here (ms) instead of the saved position ("Try again" after a failure). */
    internal const val EXTRA_START_MS = "dev.streamdl.app.player.START_MS"

    private val tokens = AtomicLong(SystemClock.elapsedRealtime())

    /** The streams of the last few requests, by token. A generated record: it cannot go into an intent. */
    private val streams = LinkedHashMap<Long, StreamItem>()

    /** Opens the full-screen player ([PlayerLauncher.play] already filtered double taps). */
    fun start(context: Context, request: PlayRequest) {
        // One player at a time: a player still alive (e.g. in picture-in-picture) is closed first.
        PlayerActivity.closeCurrent()
        Listen.stop()
        val intent = intent(context, request)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** The intent that starts the player with [request]; [startMs] as in [EXTRA_START_MS]. */
    internal fun intent(context: Context, request: PlayRequest, startMs: Long? = null): Intent {
        val intent = Intent(context, PlayerActivity::class.java).putExtra(EXTRA_REQUEST, request.toBundle())
        request.stream?.let { stream ->
            val token = tokens.incrementAndGet()
            synchronized(streams) {
                streams[token] = stream
                // Only the newest players can still ask for theirs.
                while (streams.size > MAX_KEPT_STREAMS) streams.remove(streams.keys.first())
            }
            intent.putExtra(EXTRA_STREAM_TOKEN, token)
        }
        startMs?.let { intent.putExtra(EXTRA_START_MS, it) }
        return intent
    }

    /** The stream of the request in [intent], if this process still has it (gone after a process restart). */
    internal fun streamOf(intent: Intent?): StreamItem? {
        val token = intent?.getLongExtra(EXTRA_STREAM_TOKEN, 0L)?.takeIf { it != 0L } ?: return null
        return synchronized(streams) { streams[token] }
    }

    private const val MAX_KEPT_STREAMS = 4
}
