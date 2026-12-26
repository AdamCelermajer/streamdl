package dev.streamdl.app.desktop

import java.io.File
import kotlin.concurrent.thread

/**
 * Java takes the app's start-up cache (packaging/pack.py: a start in a third of the time) only when its jars have the dates
 * they had when it was made. A zip has no time zone, so unpacking it can change them: they are set right for the next start.
 */
internal object JarDates {
    fun repair() {
        val date = System.getProperty("streamdl.jarDate")?.toLongOrNull() ?: return
        thread(name = "jar dates", isDaemon = true) {
            for (path in System.getProperty("java.class.path").split(File.pathSeparator)) {
                val jar = File(path)
                if (jar.lastModified() != date) jar.setLastModified(date)
            }
        }
    }
}
