package dev.streamdl.app.desktop

import java.lang.management.ManagementFactory
import java.time.Duration
import java.time.Instant

/** `-Dstreamdl.times=true` prints how long after the start of the process something was there. */
internal object Times {
    val on = System.getProperty("streamdl.times") == "true"

    fun mark(what: String) {
        if (!on) return
        val start = ProcessHandle.current().info().startInstant().orElse(null) ?: return
        System.err.println("TIME $what ${Duration.between(start, Instant.now()).toMillis()} ms")
    }

    private val used = HashMap<Long, Long>()
    private var usedAt = System.nanoTime()

    /** What the threads of Java alone have done since the last time, in percent of one core; mpv's own are not among them. */
    fun work(): String {
        val threads = ManagementFactory.getThreadMXBean()
        val now = System.nanoTime()
        val parts = threads.allThreadIds.toList().mapNotNull { id ->
            val total = threads.getThreadCpuTime(id).takeIf { it >= 0 } ?: return@mapNotNull null
            (total - (used.put(id, total) ?: 0)) to (threads.getThreadInfo(id)?.threadName ?: "-")
        }
        val percent = 100.0 / (now - usedAt)
        usedAt = now
        val most = parts.sortedByDescending { it.first }.take(3).joinToString(",") { "%s:%.2f".format(it.second.replace(' ', '_'), it.first * percent) }
        return "java=%.2f%% (%s) heap=%dMB".format(parts.sumOf { it.first } * percent, most, Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } shr 20)
    }
}
