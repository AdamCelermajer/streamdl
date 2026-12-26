package dev.streamdl.app.desktop.player

import dev.streamdl.app.desktop.Times
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container

/**
 * The graphics card that draws [window] is one that shares the memory of the processor, or there is
 * none. Also true when it is not known (yet): too much work for it drops pictures, too little is hardly seen.
 */
internal fun isWeakGraphics(window: Container): Boolean {
    val info = runCatching { layer(window)?.renderInfo }.getOrNull().orEmpty()
    if (Times.on) System.err.println("GPU ${info.lines().joinToString(" | ")}")
    // ("Video card: Intel(R) UHD Graphics 620"; a Mac has one name for all, and none of them is weak.)
    if ("METAL" in info.uppercase()) return false
    if ("SOFTWARE" in info.uppercase()) return true
    return isWeakGraphics(info.lineSequence().firstOrNull { "card" in it }?.substringAfter(':').orEmpty())
}

/** By what the system calls it: only one that is known to be strong is not weak. */
internal fun isWeakGraphics(name: String): Boolean {
    fun has(words: String) = Regex(words, RegexOption.IGNORE_CASE).containsMatchIn(name)
    return when {
        has("nvidia|geforce|quadro") -> has("\\b(gt|mx) ?\\d{3}\\b")
        has("\\barc\\b") -> !has("\\b[ab]\\d{3}")
        has("radeon") -> !has("\\brx ?\\d|\\bpro w?\\d|\\bvii\\b") || has("vega \\d+ graphics")
        else -> true
    }
}

private fun layer(component: Component): SkiaLayer? =
    component as? SkiaLayer ?: (component as? Container)?.components?.firstNotNullOfOrNull(::layer)
