package dev.streamdl.app.desktop

import java.time.Duration
import java.time.Instant

/** `-Dstreamdl.times=true` prints how long after the start of the process something was there. */
internal object Times {
    private val on = System.getProperty("streamdl.times") == "true"

    fun mark(what: String) {
        if (!on) return
        val start = ProcessHandle.current().info().startInstant().orElse(null) ?: return
        System.err.println("TIME $what ${Duration.between(start, Instant.now()).toMillis()} ms")
    }
}
