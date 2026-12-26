package dev.streamdl.app.desktop.player

import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container

/** The graphics card that draws [window] is one that shares the memory of the processor, or there is none. */
internal fun isWeakGraphics(window: Container): Boolean {
    val info = runCatching { layer(window)?.renderInfo }.getOrNull() ?: return false
    // ("Video card: Intel(R) UHD Graphics 620"; a Mac has one name for all, and none of them is weak.)
    if ("METAL" in info.uppercase()) return false
    if ("SOFTWARE" in info.uppercase()) return true
    return isWeakGraphics(info.lineSequence().firstOrNull { "card" in it }?.substringAfter(':') ?: return false)
}

/** By what the system calls it. */
internal fun isWeakGraphics(name: String): Boolean {
    fun has(words: String) = Regex(words, RegexOption.IGNORE_CASE).containsMatchIn(name)
    return when {
        has("intel") -> !has("\\barc\\b.*\\b[ab]\\d{3}")
        has("radeon") -> has("graphics") && !(has("\\brx\\b") && !has("vega \\d+ graphics"))
        else -> has("basic render|llvmpipe|swiftshader|adreno|vmware|virtualbox|parallels")
    }
}

private fun layer(component: Component): SkiaLayer? =
    component as? SkiaLayer ?: (component as? Container)?.components?.firstNotNullOfOrNull(::layer)
