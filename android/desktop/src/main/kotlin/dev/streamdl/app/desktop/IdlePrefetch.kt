@file:OptIn(InternalComposeUiApi::class)

package dev.streamdl.app.desktop

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.PlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import androidx.compose.ui.platform.PlatformPrefetchScheduler
import java.awt.EventQueue

/**
 * Builds the next rows of a list between two frames, before they come into sight. Android has this
 * built in; on the desktop Compose does nothing ahead by itself, and a whole row of posters is built
 * in the frame that shows it.
 */
internal class IdlePrefetch : PlatformPrefetchScheduler, PlatformPrefetchRequestScope {
    private val urgent = ArrayDeque<PlatformPrefetchRequest>()
    private val others = ArrayDeque<PlatformPrefetchRequest>()
    private var posted = false
    private var until = 0L
    private var slice = SLICE_NANOS

    override fun scheduleHighPriorityPrefetch(request: PlatformPrefetchRequest) = add(urgent, request)
    override fun scheduleLowPriorityPrefetch(request: PlatformPrefetchRequest) = add(others, request)
    override fun availableTimeNanos(): Long = (until - System.nanoTime()).coerceAtLeast(0)

    private fun add(to: ArrayDeque<PlatformPrefetchRequest>, request: PlatformPrefetchRequest) {
        to.addLast(request)
        post()
    }

    /** Behind what is waiting already: mostly the frame that asked for this. */
    private fun post() {
        if (posted) return
        posted = true
        EventQueue.invokeLater(::work)
    }

    private fun work() {
        posted = false
        until = System.nanoTime() + slice
        while (true) {
            val from = if (urgent.isNotEmpty()) urgent else others
            val request = from.firstOrNull() ?: return
            val more = with(request) { execute() }
            if (more) {
                // It begins nothing it cannot finish in time: longer the next time, or it would never begin.
                slice = (slice * 2).coerceAtMost(LONGEST_NANOS)
                break
            }
            from.remove(request)
            slice = SLICE_NANOS
            // The rest has its turn after the next events and frame.
            if (availableTimeNanos() == 0L) break
        }
        if (urgent.isNotEmpty() || others.isNotEmpty()) post()
    }

    private companion object {
        /** So short that a frame which becomes due meanwhile is still in time. */
        const val SLICE_NANOS = 4_000_000L
        const val LONGEST_NANOS = 64_000_000L
    }
}
