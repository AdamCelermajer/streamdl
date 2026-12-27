package dev.streamdl.app.desktop

import coil3.PlatformContext
import coil3.SingletonImageLoader
import java.io.File

/** The computer's memory, and giving back what the app does not need for now. */
internal object Memory {
    /** 8 GB or less: a few of them have to do for the system, the browser and this. `-Dstreamdl.ram=<GB>`: as if it had that much. */
    val isShort: Boolean by lazy { (System.getProperty("streamdl.ram")?.toLongOrNull()?.shl(30) ?: size()).let { it in 1..SHORT } }

    private fun size(): Long = runCatching {
        when (Os.current) {
            Os.WINDOWS -> Windows.memory()
            Os.MAC -> Mac.memory()
            Os.LINUX -> File("/proc/meminfo").useLines { lines -> lines.first { it.startsWith("MemTotal") }.filter(Char::isDigit).toLong() * 1024 }
        }
    }.getOrDefault(0)

    /** The screens are not looked at: their pictures are on the disk, too. (Those in sight stay.) */
    fun forgetPictures() {
        SingletonImageLoader.get(PlatformContext.INSTANCE).memoryCache?.clear()
        // Only then the pictures themselves go, which are not in Java's memory.
        System.gc()
    }

    private const val SHORT = 9L shl 30
}
