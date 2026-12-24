package dev.streamdl.ios

import androidx.compose.ui.window.ComposeUIViewController
import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.initLogging
import dev.streamdl.app.platform.IosPlatform
import dev.streamdl.app.player.IosPlayer
import dev.streamdl.app.player.VideoEngineFactory
import dev.streamdl.app.ui.StreamDlRoot
import dev.streamdl.app.ui.addons.AppLinks
import platform.UIKit.UIViewController

// The entry points the Swift app calls (Swift: `StreamDLAppKt.startApp(engines:)`, ...).
// Everything else is in :shared; this module only adds the Rust bridge (:corebridge).

/**
 * Sets the app up: the platform, the core factory (the Rust `Bridge`), the network monitor and
 * the background transfers. Call once, first thing in `application(_:didFinishLaunchingWithOptions:)`,
 * on the main thread. [engines] makes the VLCKit player of each player screen.
 */
fun startApp(engines: VideoEngineFactory) {
    IosPlatform.start(
        newBridge = { config, listener ->
            initLogging(false)
            Bridge(config, listener)
        },
        engines = engines,
    )
}

/**
 * The app's UI. [startRoute]: the tab to open on ("home", "discover", "search", "library",
 * "downloads", "settings"); null or empty: the normal start.
 */
fun mainViewController(startRoute: String?): UIViewController =
    ComposeUIViewController { StreamDlRoot(startRoute?.takeIf { it.isNotBlank() }) }

/** From `application(_:handleEventsForBackgroundURLSession:completionHandler:)`. */
fun handleBackgroundSessionEvents(identifier: String, completion: () -> Unit) =
    IosPlatform.handleBackgroundSessionEvents(identifier, completion)

/** The user tapped a download notification: the app opens its Downloads tab. (A player that is open lies over it: it closes.) */
fun openDownloads() {
    IosPlatform.openDownloads()
    IosPlayer.close()
}

/**
 * From `application(_:open:options:)`, on the main thread: a `stremio://` link. The app shows what it
 * is, and asks before it installs. A player that is open lies over the app: it closes, as on Android.
 */
fun openLink(link: String) {
    AppLinks.open(link)
    IosPlayer.close()
}
