package dev.streamdl.app.ui.addons

import dev.streamdl.app.bridge.Addon
import dev.streamdl.app.bridge.AddonOffer
import dev.streamdl.app.bridge.AddonOfferState
import dev.streamdl.app.bridge.IptvState
import dev.streamdl.app.ui.settings.addonUrlProblem

// What the addon screens decide, without any UI: see AddonRulesTest.

/** What an addon can provide, as people know it. [resource]: Stremio's word for it in the manifest. */
enum class Provides(val resource: String, val label: String) {
    Streams("stream", "Streams"),
    Catalogs("catalog", "Catalogs"),
    Subtitles("subtitles", "Subtitles"),
    Details("meta", "Details"),
    ;

    companion object {
        fun of(name: String?): Provides? = entries.firstOrNull { it.name == name }
    }
}

/** Asked without https over the internet (the core names no "http://" for one in the home network). */
val Addon.notEncrypted: Boolean get() = host.startsWith("http://")

fun Addon.provides(): List<Provides> = Provides.entries.filter { it.resource in resources }

/** "Movies", "Series", ...: what kind of titles the addon is for. Kinds only its maker knows are left out. */
fun Addon.kindLabels(): List<String> = types.mapNotNull {
    when (it.lowercase()) {
        "movie" -> "Movies"
        "series" -> "Series"
        "anime" -> "Anime"
        "tv" -> "Live TV"
        "channel" -> "Channels"
        "music" -> "Music"
        "podcast", "podcasts" -> "Podcasts"
        "radio" -> "Radio"
        else -> null
    }
}.distinct()

/** "Streams, Subtitles  ·  Movies, Series" (no line ends at the dot); null when the manifest says nothing of use. */
fun Addon.summary(): String? {
    val what = provides().joinToString(", ") { it.label }
    val kinds = kindLabels().joinToString(", ")
    return when {
        what.isEmpty() -> kinds.ifEmpty { null }
        kinds.isEmpty() -> what
        else -> "$what\u00A0\u00A0·\u00A0\u00A0$kinds"
    }
}

/**
 * The addons of the public list that match: every word of [query] is somewhere in the name, the
 * description, the host or what it provides. Those with a word in the name come first.
 */
fun findAddons(addons: List<Addon>, query: String, provides: Provides?): List<Addon> {
    val words = query.lowercase().split(' ', '\n', '\t').filter { it.isNotEmpty() }
    val fits = addons.filter { addon ->
        (provides == null || provides.resource in addon.resources) && words.all { word ->
            addon.name.contains(word, ignoreCase = true) || addon.description.orEmpty().contains(word, ignoreCase = true) ||
                addon.host.contains(word, ignoreCase = true) || addon.summary().orEmpty().contains(word, ignoreCase = true)
        }
    }
    if (words.isEmpty()) return fits
    val (named, others) = fits.partition { addon -> words.any { addon.name.contains(it, ignoreCase = true) } }
    return named + others
}

/**
 * [items] with those named in [order] in that order. They share the places they have now; the
 * rest (what a filter hides, what came in meanwhile) stays where it is.
 */
fun <T> arranged(items: List<T>, order: List<String>, key: (T) -> String): List<T> {
    val named = order.distinct().mapNotNull { name -> items.firstOrNull { key(it) == name } }
    val names = named.map(key).toSet()
    val next = named.iterator()
    return items.map { if (key(it) in names && next.hasNext()) next.next() else it }
}

/** [names] with [name] moved [by] places (less than 0: up). Null: there is no such place. */
fun moved(names: List<String>, name: String, by: Int): List<String>? {
    val from = names.indexOf(name)
    val to = from + by
    if (from < 0 || to !in names.indices) return null
    return names.toMutableList().apply { add(to, removeAt(from)) }
}

/** What was typed or pasted into the search is (also) an addon's address: then it can be installed from there. */
fun isAddonAddress(query: String): Boolean = query.isNotBlank() && addonUrlProblem(query) == null

/** An address, whole or not: no words to look for. It can hold the user's keys, so it is not kept with the screen's state. */
fun looksLikeAddress(query: String): Boolean = "://" in query || '/' in query

/**
 * The installed addon that an entry of the public list stands for: the one at its address, or a
 * configured one (another address) of the same addon on the same host.
 */
fun installedAs(addon: Addon, installed: List<Addon>): Addon? =
    installed.firstOrNull { it.transportUrl == addon.transportUrl }
        ?: installed.firstOrNull { it.id == addon.id && it.host == addon.host }
        ?: if (addon.iptv) installed.firstOrNull { it.iptv } else null

/** What the install sheet offers for the addon it shows. */
sealed interface SheetChoice {
    data object Install : SheetChoice

    /** It cannot work before it is set up on its page. */
    data object ConfigureFirst : SheetChoice
    data object Installed : SheetChoice

    /** Installed from this address, and changed by its maker since. */
    data object Update : SheetChoice

    /**
     * The addon is installed with other settings ([copies], never empty, the likeliest first):
     * replace one of them, or keep both. [replaceFirst]: replacing is what the user most likely
     * wants. Not so when the copy is from another host: an addon's id is its own word, and a
     * stranger's addon must not push out the one that is there with one tap.
     */
    data class ReplaceOrAdd(val copies: List<Addon>, val replaceFirst: Boolean) : SheetChoice
}

/**
 * [configured]: the installed addon whose Configure page was opened from this app last, if any.
 * When an addon comes back from the same host it is that one, also if its settings changed its id.
 */
fun sheetChoice(offer: AddonOffer, configured: Addon?): SheetChoice {
    val addon = offer.addon
    if (offer.state == AddonOfferState.INSTALLED) return SheetChoice.Installed
    if (addon.configurationRequired) return SheetChoice.ConfigureFirst
    if (offer.state == AddonOfferState.CHANGED) return SheetChoice.Update
    val opened = configured?.takeIf { it.host == addon.host && it.transportUrl != addon.transportUrl && !it.`protected` }
    val copies = (listOfNotNull(opened) + offer.copies.sortedByDescending { it.host == addon.host }).distinctBy { it.transportUrl }
    if (copies.isEmpty()) return SheetChoice.Install
    return SheetChoice.ReplaceOrAdd(copies, replaceFirst = copies.first().host == addon.host)
}

// ---- the IPTV subscription ------------------------------------------------------------------

/** The link of a playlist: the login is in it. */
internal fun isPlaylistLink(server: String): Boolean =
    server.contains("://") && server.contains("username=") && server.contains("password=")

/** Enough is typed to try it. */
internal fun isWholeLogin(server: String, user: String, password: String): Boolean =
    server.isNotBlank() && (isPlaylistLink(server) || (user.isNotBlank() && password.isNotBlank()))

/** "12,345 channels, 1 movie": what it has. While it is downloaded, what there is so far. */
fun IptvState.summary(): String {
    val counts = listOf(channels to "channel", movies to "movie", series to "series").filter { (n, _) -> n > 0u }
        .joinToString(", ") { (n, what) -> "${grouped(n.toLong())} $what${if (n == 1u || what == "series") "" else "s"}" }
    return when {
        loading && counts.isEmpty() -> "Downloading your lists"
        loading -> "Downloading: $counts"
        else -> counts.ifEmpty { "Nothing downloaded yet" }
    }
}

/** For the line in the settings. */
internal fun IptvState?.short(): String = when {
    this == null -> "Not configured"
    loading -> "Downloading"
    problem != null -> "Needs a look"
    channels > 0u -> "${grouped(channels.toLong())} ${if (channels == 1u) "channel" else "channels"}"
    else -> "Signed in"
}

/** 1234567 -> "1,234,567" */
internal fun grouped(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()
