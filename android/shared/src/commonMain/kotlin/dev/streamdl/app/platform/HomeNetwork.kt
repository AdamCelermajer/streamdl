package dev.streamdl.app.platform

import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Addons and video servers on a computer at home. Android 17 lets an app reach them only after the
 * user agreed ([AppPlatform.askHomeNetwork]); the user is asked when such an address is used, and
 * nobody else is. iOS asks by itself.
 */
object HomeNetwork {
    private const val ASKED = "asked"

    /** How long an address that is [closed] is waited for: behind a VPN it can answer all the same. */
    const val CLOSED_WAIT_MS = 6_000L

    private val _granted = MutableStateFlow(0)

    /** Goes up when the user has just agreed: what could not be loaded before can be asked for again. */
    val granted: StateFlow<Int> = _granted.asStateFlow()

    /** [url] is at home, and Android does not let the app go there: nothing answers, and nobody says why. */
    fun closed(url: String): Boolean = !Platform.current.homeNetworkAllowed && isHomeAddress(url)

    /**
     * Before [url] is asked for something: asks the user when that is needed. Whatever the answer,
     * the caller goes on: an address of this kind can also be behind a VPN, which is not closed.
     */
    suspend fun ask(url: String) {
        if (!closed(url)) return
        Platform.current.settings("home_network").putBoolean(ASKED, true)
        if (Platform.current.askHomeNetwork()) _granted.update { it + 1 }
    }

    /** The same for the addons that are there when the app starts: once, not at every start. */
    suspend fun askOnce(urls: List<String>) {
        val url = urls.firstOrNull(::closed) ?: return
        if (!Platform.current.settings("home_network").getBoolean(ASKED, false)) ask(url)
    }

    /** [ask], then [go]; at once when there is nothing to ask. On the main thread. */
    fun before(url: String, go: () -> Unit) {
        if (!closed(url)) return go()
        MainScope().launch {
            ask(url)
            go()
        }
    }

    /** What [go] has from [url]. Null when it is [closed]: after a few seconds, not after all the time a slow server gets. */
    suspend fun <T : Any> within(url: String, go: suspend () -> T): T? =
        if (closed(url)) withTimeoutOrNull(CLOSED_WAIT_MS) { go() } else go()

    /** [problem] of [url], with what the user can do when Android is the reason. */
    fun explained(problem: String, url: String): String =
        if (closed(url)) "$problem\n\nAllow it in the phone's Settings > Apps > StreamDL > Permissions > Nearby devices." else problem
}

private val DASHED_IP = Regex("""(\d{1,3})-(\d{1,3})-(\d{1,3})-(\d{1,3})""")

/**
 * [url] is on another device at home, as far as the address tells: a private IP address, a name
 * without a dot, "nas.local", or a name that carries the IP address ("192-168-1-5.example.com",
 * how Stremio's server and Plex get https at home).
 */
fun isHomeAddress(url: String): Boolean {
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https" && scheme != "stremio") return false
    val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
    if (authority.startsWith("[")) return isHomeIpv6(authority.substring(1).substringBefore(']').lowercase())
    val host = authority.substringBefore(':').trimEnd('.').lowercase()
    if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost")) return false
    homeIpv4(host.split('.'))?.let { return it }
    DASHED_IP.matchEntire(host.substringBefore('.'))?.let { found -> homeIpv4(found.groupValues.drop(1))?.let { return it } }
    return '.' !in host || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")
}

/** Null: these are not the four numbers of an address. */
private fun homeIpv4(parts: List<String>): Boolean? {
    val numbers = parts.mapNotNull { part -> part.toIntOrNull()?.takeIf { it in 0..255 } }
    if (parts.size != 4 || numbers.size != 4) return null
    val (a, b) = numbers
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
}

/** fc00::/7 and fe80::/10. */
private fun isHomeIpv6(address: String): Boolean {
    val first = address.substringBefore(':').toIntOrNull(16) ?: return false
    return (first and 0xfe00) == 0xfc00 || (first and 0xffc0) == 0xfe80
}
