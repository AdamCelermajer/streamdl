package dev.streamdl.app.ui.icons

import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp
import dev.streamdl.app.ui.tv.watched

// Made from docs/tv/icons.svg by docs/tv/icons.py: change the drawing, not this file.

private fun drawn(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder("House.$name", 24.dp, 24.dp, 24f, 24f).apply(block).build()

private fun ImageVector.Builder.piece(data: String, solid: Boolean, line: Float, alpha: Float, holes: Boolean = false) {
    val ink = SolidColor(Color.Black)
    addPath(
        addPathNodes(data), fill = if (solid) ink else null, fillAlpha = alpha, stroke = if (line > 0f) ink else null, strokeAlpha = alpha,
        strokeLineWidth = line, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        pathFillType = if (holes) PathFillType.EvenOdd else PathFillType.NonZero,
    )
}

private inline fun ImageVector.Builder.mirrored(block: ImageVector.Builder.() -> Unit) {
    group(scaleX = -1f, pivotX = 12f) { block() }
}

/** The television's own icons, one family: two units of line on a grid of 24, round ends. */
object House {
    val search: ImageVector by lazy { drawn("search") { piece("M4 10.75a6.75 6.75 0 1 0 13.5 0a6.75 6.75 0 1 0 -13.5 0ZM15.8 15.8l5 5", false, 2.0f, 1.0f) } }
    val settings: ImageVector by lazy { drawn("settings") { piece("M10.08 5.79L10.51 3.33L13.49 3.33L13.92 5.79L15.03 6.25L17.08 4.81L19.19 6.92L17.75 8.97L18.21 10.08L20.67 10.51L20.67 13.49L18.21 13.92L17.75 15.03L19.19 17.08L17.08 19.19L15.03 17.75L13.92 18.21L13.49 20.67L10.51 20.67L10.08 18.21L8.97 17.75L6.92 19.19L4.81 17.08L6.25 15.03L5.79 13.92L3.33 13.49L3.33 10.51L5.79 10.08L6.25 8.97L4.81 6.92L6.92 4.81L8.97 6.25ZM9.3 12a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0Z", false, 2.0f, 1.0f) } }
    val settingsOn: ImageVector by lazy { drawn("settingsOn") { piece("M10.08 5.79L10.51 3.33L13.49 3.33L13.92 5.79L15.03 6.25L17.08 4.81L19.19 6.92L17.75 8.97L18.21 10.08L20.67 10.51L20.67 13.49L18.21 13.92L17.75 15.03L19.19 17.08L17.08 19.19L15.03 17.75L13.92 18.21L13.49 20.67L10.51 20.67L10.08 18.21L8.97 17.75L6.92 19.19L4.81 17.08L6.25 15.03L5.79 13.92L3.33 13.49L3.33 10.51L5.79 10.08L6.25 8.97L4.81 6.92L6.92 4.81L8.97 6.25ZM8.1 12a3.9 3.9 0 1 0 7.8 0a3.9 3.9 0 1 0 -7.8 0Z", true, 2.0f, 1.0f, true) } }
    val person: ImageVector by lazy { drawn("person") { piece("M7.75 8a4.25 4.25 0 1 0 8.5 0a4.25 4.25 0 1 0 -8.5 0ZM4.2 20.7c.7-3.7 3.8-5.7 7.8-5.7s7.1 2 7.8 5.7", false, 2.0f, 1.0f) } }
    val personOn: ImageVector by lazy { drawn("personOn") { piece("M7.75 8a4.25 4.25 0 1 0 8.5 0a4.25 4.25 0 1 0 -8.5 0Z", true, 2.0f, 1.0f, true); piece("M4.2 20.7c.7-3.7 3.8-5.7 7.8-5.7s7.1 2 7.8 5.7Z", true, 2.0f, 1.0f, true) } }
    val play: ImageVector by lazy { drawn("play") { piece("M5.43 6.15A2.54 2.54 0 0 1 9.24 3.95L19.4 9.8A2.54 2.54 0 0 1 19.4 14.2L9.24 20.05A2.54 2.54 0 0 1 5.43 17.85Z", true, 0f, 1.0f) } }
    val pause: ImageVector by lazy { drawn("pause") { piece("M7.15 4h1.5a1.75 1.75 0 0 1 1.75 1.75v12.5A1.75 1.75 0 0 1 8.65 20h-1.5A1.75 1.75 0 0 1 5.4 18.25V5.75A1.75 1.75 0 0 1 7.15 4ZM15.35 4h1.5A1.75 1.75 0 0 1 18.6 5.75v12.5A1.75 1.75 0 0 1 16.85 20h-1.5A1.75 1.75 0 0 1 13.6 18.25V5.75A1.75 1.75 0 0 1 15.35 4Z", true, 0f, 1.0f) } }
    val back10: ImageVector by lazy { drawn("back10") { piece("M12.2 4.5a8.25 8.25 0 1 1-7.7 5.3M15 1.7 12 4.5l3 2.8", false, 2.0f, 1.0f); piece("M8.2 10.6l1.5-1v5.9", false, 1.7f, 1.0f); piece("M12.299999999999999 11.4a1.75 1.75 0 0 1 3.5 0v2.4a1.75 1.75 0 0 1-3.5 0Z", false, 1.7f, 1.0f) } }
    val forward10: ImageVector by lazy { drawn("forward10") { mirrored { piece("M12.2 4.5a8.25 8.25 0 1 1-7.7 5.3M15 1.7 12 4.5l3 2.8", false, 2.0f, 1.0f) }; piece("M8.2 10.6l1.5-1v5.9", false, 1.7f, 1.0f); piece("M12.299999999999999 11.4a1.75 1.75 0 0 1 3.5 0v2.4a1.75 1.75 0 0 1-3.5 0Z", false, 1.7f, 1.0f) } }
    val previous: ImageVector by lazy { drawn("previous") { piece("M5.5 5v14", false, 2.0f, 1.0f); mirrored { piece("M3.01 6.91A2.21 2.21 0 0 1 6.32 4.99L15.17 10.08A2.21 2.21 0 0 1 15.17 13.92L6.32 19.01A2.21 2.21 0 0 1 3.01 17.09Z", true, 0f, 1.0f) } } }
    val next: ImageVector by lazy { drawn("next") { piece("M18.5 5v14", false, 2.0f, 1.0f); piece("M3.01 6.91A2.21 2.21 0 0 1 6.32 4.99L15.17 10.08A2.21 2.21 0 0 1 15.17 13.92L6.32 19.01A2.21 2.21 0 0 1 3.01 17.09Z", true, 0f, 1.0f) } }
    val restart: ImageVector by lazy { drawn("restart") { piece("M4.6 4.2v5h5M5 9a8.25 8.25 0 1 1-1.1 5.2", false, 2.0f, 1.0f) } }
    val library: ImageVector by lazy { drawn("library") { piece("M7.6 3.8h8.8A1.9 1.9 0 0 1 18.3 5.7V20.2L12 15.9 5.7 20.2V5.7A1.9 1.9 0 0 1 7.6 3.8Z", false, 2.0f, 1.0f) } }
    val libraryOn: ImageVector by lazy { drawn("libraryOn") { piece("M7.6 3.8h8.8A1.9 1.9 0 0 1 18.3 5.7V20.2L12 15.9 5.7 20.2V5.7A1.9 1.9 0 0 1 7.6 3.8Z", true, 2.0f, 1.0f, true) } }
    val plus: ImageVector by lazy { drawn("plus") { piece("M12 4.5v15M4.5 12h15", false, 2.0f, 1.0f) } }
    val check: ImageVector by lazy { drawn("check") { piece("M4.5 12.8l5 5L19.8 7", false, 2.0f, 1.0f) } }
    val watched: ImageVector by lazy { drawn("watched") { piece("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0ZM7.9 12.4l2.9 2.9 5.5-5.9", false, 2.0f, 1.0f) } }
    val watchedOn: ImageVector by lazy { drawn("watchedOn") { piece("M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0ZM7.2 12.500 8.700 11l2.200 2.200 4.700-5 1.550 1.450-6.200 6.600Z", true, 0f, 1.0f, true) } }
    val download: ImageVector by lazy { drawn("download") { piece("M12 3.8v11.4M7.2 10.6l4.8 4.8 4.8-4.8M4.5 20.2h15", false, 2.0f, 1.0f) } }
    val trailer: ImageVector by lazy { drawn("trailer") { piece("M6.5 4.8h11a3 3 0 0 1 3 3v8.4a3 3 0 0 1-3 3h-11a3 3 0 0 1-3-3V7.8a3 3 0 0 1 3-3Z", false, 2.0f, 1.0f); piece("M9.49 9.49A1.09 1.09 0 0 1 11.12 8.55L15.48 11.06A1.09 1.09 0 0 1 15.48 12.94L11.12 15.45A1.09 1.09 0 0 1 9.49 14.51Z", true, 0f, 1.0f) } }
    val more: ImageVector by lazy { drawn("more") { piece("M3.25 12a1.75 1.75 0 1 0 3.5 0a1.75 1.75 0 1 0 -3.5 0Z", true, 0f, 1.0f); piece("M10.25 12a1.75 1.75 0 1 0 3.5 0a1.75 1.75 0 1 0 -3.5 0Z", true, 0f, 1.0f); piece("M17.25 12a1.75 1.75 0 1 0 3.5 0a1.75 1.75 0 1 0 -3.5 0Z", true, 0f, 1.0f) } }
    val subtitles: ImageVector by lazy { drawn("subtitles") { piece("M6 4.8h12a3 3 0 0 1 3 3v8.4a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V7.8a3 3 0 0 1 3-3ZM7 11.4h2.2M13 11.4h4M7 15h4M14.8 15H17", false, 2.0f, 1.0f) } }
    val subtitlesOn: ImageVector by lazy { drawn("subtitlesOn") { piece("M6 3.8h12a4 4 0 0 1 4 4v8.4a4 4 0 0 1-4 4H6a4 4 0 0 1-4-4V7.800a4 4 0 0 1 4-4ZM6 10.400v2h4.200v-2ZM12.200 10.400v2H18v-2ZM6 14v2h6v-2ZM14 14v2h4v-2Z", true, 0f, 1.0f, true) } }
    val audio: ImageVector by lazy { drawn("audio") { piece("M4 10.2v3.6M8 7v10M12 3.8v16.4M16 7.8v8.4M20 10.4v3.2", false, 2.0f, 1.0f) } }
    val speed: ImageVector by lazy { drawn("speed") { piece("M5 18.4a9.2 9.2 0 1 1 14 0M12 13.4l4-4.2", false, 2.0f, 1.0f); piece("M10.4 13.4a1.6 1.6 0 1 0 3.2 0a1.6 1.6 0 1 0 -3.2 0Z", true, 0f, 1.0f) } }
    val fit: ImageVector by lazy { drawn("fit") { piece("M3.600 9V7.600a3 3 0 0 1 3-3H8.400M15.600 4.600h1.800a3 3 0 0 1 3 3V9M20.400 15v1.400a3 3 0 0 1-3 3h-1.800M8.400 19.400H6.600a3 3 0 0 1-3-3V15", false, 2.0f, 1.0f) } }
    val episodes: ImageVector by lazy { drawn("episodes") { piece("M5.8 8.2h8.9a2.8 2.8 0 0 1 2.8 2.8v6a2.8 2.8 0 0 1-2.8 2.8H5.8A2.8 2.8 0 0 1 3 17v-6a2.8 2.8 0 0 1 2.8-2.8ZM7.2 4.2h10.6A3.2 3.2 0 0 1 21 7.4v8", false, 2.0f, 1.0f) } }
    val live: ImageVector by lazy { drawn("live") { piece("M9.8 12a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0Z", true, 0f, 1.0f); piece("M7.6 7.6a6.2 6.2 0 0 0 0 8.8M16.4 7.6a6.2 6.2 0 0 1 0 8.8M4.4 4.4a10.7 10.7 0 0 0 0 15.2M19.6 4.4a10.7 10.7 0 0 1 0 15.2", false, 2.0f, 1.0f) } }
    val external: ImageVector by lazy { drawn("external") { piece("M14.2 4h5.8v5.8M20 4l-8.6 8.6M10 5H7a3 3 0 0 0-3 3v9a3 3 0 0 0 3 3h9a3 3 0 0 0 3-3v-3", false, 2.0f, 1.0f) } }
    val bolt: ImageVector by lazy { drawn("bolt") { piece("M13.6 3 5.6 13.4h5.2L10.2 21l8.2-10.6h-5.3Z", true, 1.6f, 1.0f) } }
    val people: ImageVector by lazy { drawn("people") { piece("M5.499999999999999 8.2a3.7 3.7 0 1 0 7.4 0a3.7 3.7 0 1 0 -7.4 0ZM2.6 19.8c.6-3.4 3.2-5.2 6.6-5.2s6 1.8 6.6 5.2M15.8 4.9a3.7 3.7 0 0 1 0 6.6M18 15c1.9.7 3.1 2.3 3.5 4.8", false, 2.0f, 1.0f) } }
    val addon: ImageVector by lazy { drawn("addon") { piece("M9.7 5.2a2.3 2.3 0 0 1 4.6 0v1.3h3.2A1.9 1.9 0 0 1 19.4 8.4v3h-1.3a2.3 2.3 0 0 0 0 4.6h1.3v2.6a1.9 1.9 0 0 1-1.9 1.9H6.5a1.9 1.9 0 0 1-1.9-1.9V16h1.3a2.3 2.3 0 0 0 0-4.6H4.6v-3a1.9 1.9 0 0 1 1.9-1.9h3.2Z", false, 2.0f, 1.0f) } }
    val folder: ImageVector by lazy { drawn("folder") { piece("M3.4 7.6A2.6 2.6 0 0 1 6 5h3.4l2.4 2.6H18a2.6 2.6 0 0 1 2.6 2.6v6.4a2.6 2.6 0 0 1-2.6 2.6H6a2.6 2.6 0 0 1-2.6-2.6Z", false, 2.0f, 1.0f) } }
    val storage: ImageVector by lazy { drawn("storage") { piece("M6 5h12a2.6 2.6 0 0 1 2.6 2.6v8.8A2.6 2.6 0 0 1 18 19H6a2.6 2.6 0 0 1-2.6-2.6V7.6A2.6 2.6 0 0 1 6 5ZM3.6 13h16.8", false, 2.0f, 1.0f); piece("M15.400000000000002 16a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0Z", true, 0f, 1.0f) } }
    val info: ImageVector by lazy { drawn("info") { piece("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0ZM12 11.2v5.2", false, 2.0f, 1.0f); piece("M10.75 7.7a1.25 1.25 0 1 0 2.5 0a1.25 1.25 0 1 0 -2.5 0Z", true, 0f, 1.0f) } }
    val tv: ImageVector by lazy { drawn("tv") { piece("M6 4.8h12a3 3 0 0 1 3 3v6.6a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3V7.8a3 3 0 0 1 3-3ZM8.4 21h7.2", false, 2.0f, 1.0f) } }
    val film: ImageVector by lazy { drawn("film") { piece("M6.4 3.6h11.2a2.6 2.6 0 0 1 2.6 2.6v11.6a2.6 2.6 0 0 1-2.6 2.6H6.4a2.6 2.6 0 0 1-2.6-2.6V6.2a2.6 2.6 0 0 1 2.6-2.6ZM8.4 3.6v16.8M15.6 3.6v16.8M3.8 9.2h4.6M3.8 14.8h4.6M15.6 9.2h4.6M15.6 14.8h4.6", false, 2.0f, 1.0f) } }
    val series: ImageVector by lazy { drawn("series") { piece("M6 8h12a3 3 0 0 1 3 3v6a3 3 0 0 1-3 3H6a3 3 0 0 1-3-3v-6a3 3 0 0 1 3-3ZM8 3.4 12 8l4-4.6", false, 2.0f, 1.0f) } }
    val music: ImageVector by lazy { drawn("music") { piece("M4.300000000000001 17.6a2.9 2.9 0 1 0 5.8 0a2.9 2.9 0 1 0 -5.8 0ZM13.999999999999998 15.6a2.9 2.9 0 1 0 5.8 0a2.9 2.9 0 1 0 -5.8 0ZM10.1 17.6V6.4l9.7-2.2v11.4", false, 2.0f, 1.0f) } }
    val radio: ImageVector by lazy { drawn("radio") { piece("M5.8 8.6h12.4a2.8 2.8 0 0 1 2.8 2.8v6a2.8 2.8 0 0 1-2.8 2.8H5.8A2.8 2.8 0 0 1 3 17.4v-6a2.8 2.8 0 0 1 2.8-2.8ZM7 8.4l10.4-4.6M14.4 14.4h2.8", false, 2.0f, 1.0f); piece("M6.5 14.4a2.1 2.1 0 1 0 4.2 0a2.1 2.1 0 1 0 -4.2 0Z", true, 0f, 1.0f) } }
    val right: ImageVector by lazy { drawn("right") { piece("M9 4.8l7.2 7.2L9 19.2", false, 2.0f, 1.0f) } }
    val left: ImageVector by lazy { drawn("left") { piece("M15 4.8L7.8 12l7.2 7.2", false, 2.0f, 1.0f) } }
    val down: ImageVector by lazy { drawn("down") { piece("M4.8 9l7.2 7.2L19.2 9", false, 2.0f, 1.0f) } }
    val updown: ImageVector by lazy { drawn("updown") { piece("M7.4 9.2 12 4.6l4.6 4.6M7.4 14.8l4.6 4.6 4.6-4.6", false, 2.0f, 1.0f) } }
    val close: ImageVector by lazy { drawn("close") { piece("M5.8 5.8l12.4 12.4M18.2 5.8 5.8 18.2", false, 2.0f, 1.0f) } }
    val star: ImageVector by lazy { drawn("star") { piece("M12.00 4.00L14.44 9.24L20.18 9.94L15.95 13.88L17.05 19.56L12.00 16.75L6.95 19.56L8.05 13.88L3.82 9.94L9.56 9.24Z", true, 2.0f, 1.0f) } }
    val clock: ImageVector by lazy { drawn("clock") { piece("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0ZM12 7v5.2l3.4 2.1", false, 2.0f, 1.0f) } }
    val retry: ImageVector by lazy { drawn("retry") { piece("M19.6 4.2v5h-5M19.2 9a8.25 8.25 0 1 0 .9 5.2", false, 2.0f, 1.0f) } }
    val offline: ImageVector by lazy { drawn("offline") { piece("M4 4l16 16M8.6 15.4a4.9 4.9 0 0 1 5.6-.9M5 11.6a10 10 0 0 1 4.2-2.4M13.4 8.6A10 10 0 0 1 19 11.6", false, 2.0f, 1.0f); piece("M10.6 19a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0 -2.8 0Z", true, 0f, 1.0f) } }
    val warning: ImageVector by lazy { drawn("warning") { piece("M10.3 4.6a2 2 0 0 1 3.4 0l7 12a2 2 0 0 1-1.7 3H5a2 2 0 0 1-1.7-3ZM12 9.4v4", false, 2.0f, 1.0f); piece("M10.8 16.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0 -2.4 0Z", true, 0f, 1.0f) } }
    val trash: ImageVector by lazy { drawn("trash") { piece("M4.5 6.6h15M9 6.4V5a1.6 1.6 0 0 1 1.6-1.6h2.8A1.6 1.6 0 0 1 15 5v1.4M6.4 6.8l.8 11.4a2.4 2.4 0 0 0 2.4 2.2h4.8a2.4 2.4 0 0 0 2.4-2.2l.8-11.4", false, 2.0f, 1.0f) } }

    /** In place of Material's, by its name there; null: that one has no counterpart. */
    internal fun insteadOf(name: String): ImageVector? = when (name.substringAfterLast('.')) {
        "Person" -> person
        "LiveTv" -> live
        "MusicNote" -> music
        "Radio" -> radio
        "ArrowDropDown" -> down
        "FolderOpen" -> folder
        "Add" -> plus
        "ArrowDownward" -> download
        "Audiotrack" -> audio
        "Star" -> star
        "Check" -> check
        "CheckCircle" -> watchedOn
        "CheckCircleOutline" -> watched
        "Close" -> close
        "CloudOff" -> offline
        "DeleteOutline" -> trash
        "Download" -> download
        "DownloadDone" -> check
        "ErrorOutline" -> warning
        "Extension" -> addon
        "Forward10" -> forward10
        "KeyboardArrowRight" -> right
        "List" -> episodes
        "Movie" -> film
        "OpenInNew" -> external
        "Pause" -> pause
        "PlayArrow" -> play
        "Refresh" -> retry
        "Replay10" -> back10
        "Schedule" -> clock
        "Search" -> search
        "Settings" -> settings
        "Speed" -> speed
        "Subtitles" -> subtitles
        "VideoLibrary" -> library
        "MoreVert" -> more
        "SkipNext" -> next
        "VolumeUp" -> audio
        else -> null
    }
}
