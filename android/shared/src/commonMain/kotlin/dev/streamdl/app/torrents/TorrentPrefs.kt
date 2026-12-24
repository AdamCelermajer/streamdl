package dev.streamdl.app.torrents

import dev.streamdl.app.Offered
import dev.streamdl.app.bridge.TorrentOptions
import dev.streamdl.app.platform.KeyValueStore

/** Settings > Torrents: the streams that are plain torrents. The app fetches them itself, from the people who share them. */
data class TorrentPrefs(
    val enabled: Boolean = true,
    /** The user has read the notice (others see the device's internet address) and agreed. */
    val accepted: Boolean = false,
    /** Torrents may also use mobile data. Only a choice with [Offered.wifiOnlyTorrents]. */
    val mobileData: Boolean = !Offered.wifiOnlyTorrents,
) {
    fun options() = TorrentOptions(enabled = enabled, accepted = accepted, mobileData = mobileData)
}

/** Keeps [TorrentPrefs] in the app's preferences (the group [NAME]). */
class TorrentPrefsStore(private val store: KeyValueStore) {
    fun load(): TorrentPrefs {
        val usual = TorrentPrefs()
        return TorrentPrefs(
            enabled = store.getBoolean(KEY_ENABLED, usual.enabled),
            accepted = store.getBoolean(KEY_ACCEPTED, usual.accepted),
            // What an older version stored does not count while there is no way to change it.
            mobileData = if (Offered.wifiOnlyTorrents) store.getBoolean(KEY_MOBILE_DATA, usual.mobileData) else true,
        )
    }

    fun save(prefs: TorrentPrefs) {
        store.putBoolean(KEY_ENABLED, prefs.enabled)
        store.putBoolean(KEY_ACCEPTED, prefs.accepted)
        store.putBoolean(KEY_MOBILE_DATA, prefs.mobileData)
    }

    companion object {
        const val NAME = "torrents"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ACCEPTED = "accepted"
        private const val KEY_MOBILE_DATA = "mobile_data"
    }
}
