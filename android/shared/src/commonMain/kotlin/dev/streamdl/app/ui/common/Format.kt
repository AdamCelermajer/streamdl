package dev.streamdl.app.ui.common

import dev.streamdl.app.bridge.CatalogRow
import kotlin.math.floor

/**
 * Sizes everywhere in the app: decimal units (1 GB = 1000 MB), the units storage and the
 * system's own file sizes use. A no-break space between number and unit: a line never ends
 * between "467" and "MB".
 */
fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    return if (unit == 0 || value >= 100) "${fixed0(value)}\u00A0${units[unit]}"
    else "${fixed1(value)}\u00A0${units[unit]}"
}

fun formatSpeed(bps: Long): String = formatBytes(bps) + "/s"

fun formatEta(secs: Long): String = formatSpan(secs) + " left"

/** "40 s", "12 min", "1 h 5 min". */
fun formatSpan(secs: Long): String = when {
    secs < 60 -> "$secs\u00A0s"
    secs < 3600 -> "${secs / 60}\u00A0min"
    else -> "${secs / 3600}\u00A0h ${(secs % 3600) / 60}\u00A0min"
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

fun episodeCode(season: Int?, episode: Int?): String? =
    if (season != null && episode != null) "S${twoDigits(season)}E${twoDigits(episode)}" else null

/**
 * A name for a tile without a picture. File names ("Some.Show.S01E02.1080p.WEB.mkv") have no
 * spaces to wrap at: their dots and underscores become spaces.
 */
fun tileText(name: String): String {
    val trimmed = name.trim()
    if (trimmed.any { it.isWhitespace() } || trimmed.none { it == '.' || it == '_' }) return trimmed
    return trimmed.replace('.', ' ').replace('_', ' ').trim()
}

/**
 * Row titles come ready to show, but two rows can share one (two addons that both have a movie
 * search): those get their addon's name added.
 */
fun List<CatalogRow>.withAddonOnSharedTitles(between: String = "  ·  "): List<CatalogRow> {
    val counts = groupingBy { it.title }.eachCount()
    return map { row ->
        val shared = (counts[row.title] ?: 0) > 1
        if (shared && row.addonName.isNotBlank() && !row.title.contains(row.addonName, ignoreCase = true)) {
            row.copy(title = "${row.title}$between${row.addonName}")
        } else {
            row
        }
    }
}

// Number formatting without java.util.Formatter (common code): what `%.0f`, `%.1f` and `%02d`
// with Locale.US printed (half up).
internal fun fixed0(v: Double): String = floor(v + 0.5).toLong().toString()

internal fun fixed1(v: Double): String {
    val tenths = floor(v * 10 + 0.5).toLong()
    return "${tenths / 10}.${tenths % 10}"
}

internal fun twoDigits(n: Int): String = if (n in 0..9) "0$n" else n.toString()

/**
 * Percent-encodes [s] for a route segment, as Android's `Uri.encode` does: letters, digits and
 * `_-!.~'()*` stay, everything else is UTF-8 bytes as %XX.
 */
fun uriEncode(s: String): String {
    val keep = "_-!.~'()*"
    val out = StringBuilder(s.length)
    for (b in s.encodeToByteArray()) {
        val c = (b.toInt() and 0xFF)
        val ch = c.toChar()
        if (c < 0x80 && (ch.isLetterOrDigit() || ch in keep)) out.append(ch)
        else out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
    }
    return out.toString()
}
