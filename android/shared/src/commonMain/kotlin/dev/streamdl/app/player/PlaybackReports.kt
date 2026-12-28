package dev.streamdl.app.player

import dev.streamdl.app.bridge.ProgressReport
import dev.streamdl.app.core.CoreProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * The progress reports of the player, one after the other in the order they were made (as on
 * Android: sent each on its own they could overtake each other). Main thread only.
 */
internal object PlaybackReports {
    private class Queued(val report: ProgressReport?, val then: (() -> Unit)?)

    private val queue = Channel<Queued>(Channel.UNLIMITED)
    private var sending = false

    fun send(report: ProgressReport) = enqueue(Queued(report, null))

    /** [done] runs, on any thread, once every report made before it went out (or failed). */
    fun afterSent(done: () -> Unit) = enqueue(Queued(null, done))

    /** Returns when every report made so far went out (or failed). */
    suspend fun sent() {
        val done = CompletableDeferred<Unit>()
        afterSent { done.complete(Unit) }
        done.await()
    }

    private fun enqueue(item: Queued) {
        if (!sending) {
            sending = true
            // Not a player's scope: the last report is made while the player goes away.
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                for (next in queue) {
                    next.report?.let { report ->
                        try {
                            CoreProvider.await().reportProgress(report)
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                        }
                    }
                    next.then?.invoke()
                }
            }
        }
        queue.trySend(item)
    }
}
