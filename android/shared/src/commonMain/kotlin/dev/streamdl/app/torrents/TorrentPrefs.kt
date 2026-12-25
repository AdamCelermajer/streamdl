package dev.streamdl.app.torrents

import dev.streamdl.app.Offered
import dev.streamdl.app.bridge.TorrentOptions
import dev.streamdl.app.platform.KeyValueStore

/** The streams that are plain torrents: the app fetches them itself, from the people who share them. */
data class TorrentPrefs(
    /** Torrents may also use mobile data. Only a choice with [Offered.wifiOnlyTorrents]. */
    val mobileData: Boolean = !Offered.wifiOnlyTorrents,
) {
    fun options() = TorrentOptions(enabled = true, accepted = true, mobileData = mobileData)
}

/** Keeps [TorrentPrefs] in the app's preferences (the group [NAME]). */
class TorrentPrefsStore(private val store: KeyValueStore) {
    /** What an older version stored does not count while there is no way to change it. */
    fun load(): TorrentPrefs = TorrentPrefs(mobileData = if (Offered.wifiOnlyTorrents) store.getBoolean(KEY_MOBILE_DATA, TorrentPrefs().mobileData) else true)

    fun save(prefs: TorrentPrefs) = store.putBoolean(KEY_MOBILE_DATA, prefs.mobileData)

    companion object {
        const val NAME = "torrents"
        private const val KEY_MOBILE_DATA = "mobile_data"
    }
}
