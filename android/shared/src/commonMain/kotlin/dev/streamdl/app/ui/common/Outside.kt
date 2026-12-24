package dev.streamdl.app.ui.common

import androidx.compose.ui.platform.UriHandler
import dev.streamdl.app.ui.addons.AppLinks

/** "stremio:///detail/...": a page of this app, too. */
fun isAppPage(url: String): Boolean = url.trim().startsWith("stremio:", ignoreCase = true)

/**
 * Where an address that is no video opens (`StreamSource.External`, a trailer): "in YouTube", "in
 * the browser". A page of Stremio opens in this app.
 */
fun placeOf(url: String): String {
    val address = url.trim()
    if (isAppPage(address)) return "in this app"
    val host = address.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@').substringBefore(':').lowercase()
    val youtube = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
    return if (youtube) "in YouTube" else "in the browser"
}

/** Opens [url] outside the player: the YouTube app has its own links, the rest is for the browser. False: nothing on the device can. */
fun UriHandler.openOutside(url: String): Boolean {
    if (isAppPage(url)) {
        AppLinks.open(url)
        return true
    }
    return runCatching { openUri(url) }.isSuccess
}
