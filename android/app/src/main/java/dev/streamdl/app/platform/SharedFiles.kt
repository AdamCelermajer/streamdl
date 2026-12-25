package dev.streamdl.app.platform

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/**
 * The address by which another app gets the downloaded file at [path] (or its saved subtitles).
 * Only the app that is started may read it, and only this file: the intent has to carry
 * FLAG_GRANT_READ_URI_PERMISSION. Throws IllegalArgumentException for anything but a download.
 */
internal fun addressForOthers(context: Context, path: String): Uri =
    if (path.startsWith("content://${PickedFolderFiles.PROVIDER}/")) Uri.parse(path) else FileProvider.getUriForFile(context, "${context.packageName}.files", File(path))

/** "video/x-matroska"; "video/&#42;" when the name does not tell. */
internal fun videoType(path: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())?.takeIf { it.startsWith("video/") } ?: "video/*"

/** The address the app's own player opens a downloaded video by. */
internal fun fileAddress(path: String): Uri = if (path.startsWith("/")) Uri.fromFile(File(path)) else Uri.parse(path)

/** Whether a downloaded video is there. Can take a moment for a file on a card. */
internal fun isFileThere(context: Context, path: String): Boolean = if (path.startsWith("/")) File(path).exists() else try {
    context.contentResolver.openFileDescriptor(Uri.parse(path), "r")?.use { true } ?: false
} catch (e: IOException) {
    false
} catch (e: RuntimeException) { // a SecurityException, or what the provider passes on
    false
}
