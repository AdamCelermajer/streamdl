package dev.streamdl.app.platform

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/**
 * The address by which another app gets the downloaded file at [path] (or its saved subtitles).
 * Only the app that is started may read it, and only this file: the intent has to carry
 * FLAG_GRANT_READ_URI_PERMISSION. Throws IllegalArgumentException for anything but a download.
 */
internal fun addressForOthers(context: Context, path: String): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.files", File(path))

/** "video/x-matroska"; "video/&#42;" when the name does not tell. */
internal fun videoType(path: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())?.takeIf { it.startsWith("video/") } ?: "video/*"
