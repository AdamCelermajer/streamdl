package dev.streamdl.app.ui.addons

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the app was asked to open from outside, or from deep inside a screen, until [AddonHost]
 * (or the screen it is for) takes it. Process-wide: a `stremio://` link can start the app, long
 * before the UI and the core are there.
 *
 * Links are never logged: an addon's address can hold the user's keys.
 */
object AppLinks {
    private val _pending = MutableStateFlow<String?>(null)

    /** A `stremio://` link that the browser (or another app) handed over. The newest one wins. */
    val pending: StateFlow<String?> = _pending.asStateFlow()

    /** Words to look for: taken by the search screen. */
    val search = MutableStateFlow<String?>(null)

    /** A video whose list of streams is to be opened: taken by its title's page. */
    val video = MutableStateFlow<LinkedVideo?>(null)

    /** The list of addons is to be opened, with this filter chosen. */
    val browse = MutableStateFlow<BrowseRequest?>(null)

    /** The login of the IPTV subscription is to be opened. */
    val iptv = MutableStateFlow(false)

    /** Android: the link activity; iOS: the app delegate. Any thread. Nothing is installed by this. */
    fun open(link: String) {
        _pending.value = link
    }

    fun taken(link: String) {
        _pending.compareAndSet(link, null)
    }

    /** Opens the list of addons, from any screen. */
    fun browseAddons(provides: Provides? = null) {
        browse.value = BrowseRequest(provides)
    }
}

/** [streams] false: only its season is shown (an episode that is not out yet). */
data class LinkedVideo(val metaId: String, val videoId: String, val streams: Boolean = true)

class BrowseRequest(val provides: Provides?)
