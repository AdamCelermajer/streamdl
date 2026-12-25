package dev.streamdl.app.ui.settings

private val SCHEME = Regex("^(https?|stremio)://", RegexOption.IGNORE_CASE)

/**
 * The address as the core takes it. One without "https://" gets "stremio://": the core then asks
 * with https, and in the home network also without.
 */
fun addonAddress(typed: String): String {
    val text = typed.trim()
    return if (text.isEmpty() || "://" in text) text else "stremio://$text"
}

/**
 * What is wrong with an addon address typed or pasted on the page of the addons, before anything is asked of
 * the network; null when it looks like one: http(s)://, stremio:// or nothing, then a server name with a
 * dot, localhost, or any name with a port (an addon on the local network).
 */
fun addonUrlProblem(url: String): String? {
    val text = addonAddress(url)
    if (text.isEmpty()) return "Paste the addon's address."
    if (text.any { it.isWhitespace() }) return "An address has no spaces."
    val scheme = SCHEME.find(text) ?: return "The address must start with https:// or stremio://."
    val authority = authorityOf(text.substring(scheme.range.last + 1))
    val host = authority.substringBefore(':')
    val hasPort = authority.length > host.length + 1
    val looksLikeHost = host.isNotEmpty() && (host.contains('.') || host.equals("localhost", ignoreCase = true) || hasPort)
    if (!looksLikeHost) return "This address is not complete."
    return null
}

private fun authorityOf(rest: String) = rest.substringBefore('/').substringBefore('?').substringAfterLast('@')

/** The server of an address, the only part of it that is shown. */
fun addonHost(url: String): String = authorityOf(addonAddress(url).substringAfter("://"))
