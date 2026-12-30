package dev.streamdl.app.platform

import platform.UIKit.UIApplication

/**
 * Keeps the screen on while a film plays, and while a torrent is downloaded: with the screen locked iOS stops the
 * app, and the download with it (links go on in their own session, [Transfers]). Main thread only.
 */
internal object Awake {
    private var watching = false
    private var downloading = false

    fun watching(on: Boolean) {
        watching = on
        tell()
    }

    fun downloading(on: Boolean) {
        downloading = on
        tell()
    }

    private fun tell() {
        UIApplication.sharedApplication.idleTimerDisabled = watching || downloading
    }
}
