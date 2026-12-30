@file:OptIn(ExperimentalForeignApi::class)

package dev.streamdl.app.platform

import coil3.ComponentRegistry
import coil3.annotation.ExperimentalCoilApi
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.BridgeInterface
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.DownloadState
import dev.streamdl.app.bridge.EventListener
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.RustCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.player.IosPlayer
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.VideoEngineFactory
import dev.streamdl.app.torrents.TorrentPrefsStore
import dev.streamdl.app.ui.common.uriEncode
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVKit.AVPictureInPictureController
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIDevice
import platform.UIKit.popoverPresentationController
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

/**
 * The iOS side of the shared UI ([AppPlatform]). Created once by the app at launch
 * ([IosPlatform.start], called from Swift through `:iosframework`), before any UI.
 *
 * - Folders (docs/IOS_DESIGN.md 5.1): data in Library/Application Support/StreamDL, cache in
 *   Library/Caches/StreamDL, downloads in Documents (Movies/, Shows/: visible in the Files app).
 * - Keys in the Keychain ([Keychain]); settings in NSUserDefaults.
 * - Downloads: Rust resolves them, a background URLSession moves the bytes ([Transfers]).
 * - The player: VLCKit behind [dev.streamdl.app.player.VideoEngine], made by Swift.
 */
class IosPlatform private constructor(
    private val newBridge: (BridgeConfig, EventListener) -> BridgeInterface,
    private val engines: VideoEngineFactory,
) : AppPlatform {
    /** The backdrop stands in for every episode without a picture: asked for once, not once each. */
    @OptIn(ExperimentalCoilApi::class)
    override fun setUpPictures(parts: ComponentRegistry.Builder) {
        parts.add(KtorNetworkFetcherFactory(concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() }))
        parts.add(PictureDecoder.Factory)
    }

    override val picturesAhead: Boolean get() = true

    override val appVersion: String =
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0.0.0"
    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    override val isDebug: Boolean = kotlin.native.Platform.isDebugBinary
    override val name: String = "iOS"

    override val hasTorrentEngine: Boolean = true
    override val torrentsNeedApp: Boolean = true
    override val asksForSmallWindow: Boolean by lazy { AVPictureInPictureController.isPictureInPictureSupported() }

    private val online = MutableStateFlow(true)
    @kotlin.concurrent.Volatile
    private var metered = false
    private val openDownloads = MutableStateFlow(false)
    // Whether the core of this run has the storage key (set when the core is made, before the
    // transfers look at the queue): without it, downloads whose stream is sealed are not in the
    // queue, and their background tasks must be left alone (as on Android).
    @kotlin.concurrent.Volatile
    private var coreHasStorageKey = false
    private val transfers = Transfers(cleanUpAllowed = { coreHasStorageKey })

    override fun isOnline(): Boolean = online.value
    override fun observeOnline(): Flow<Boolean> = online.asStateFlow()
    override fun isMetered(): Boolean = metered

    // The background URLSession runs by itself.
    override fun ensureDownloadsRunning() {}

    override fun cancelFinishedNotifications(downloadIds: List<String>) = Notifications.cancelFinished(downloadIds)

    override fun play(request: PlayRequest) = IosPlayer.present(request, engines)

    override val otherPlayerLabel: String = "Open in VLC"

    /** VLC's own links (vlc-x-callback) take an address and nothing else: no request headers, no place to start at. */
    override suspend fun playElsewhere(request: PlayRequest, startMs: Long): String? {
        if (request.headers.isNotEmpty()) return "VLC cannot open this stream: it needs more than a link"
        val link = NSURL.URLWithString("vlc-x-callback://x-callback-url/stream?url=${uriEncode(request.url)}") ?: return "VLC cannot open this link"
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { done ->
                UIApplication.sharedApplication.openURL(link, options = emptyMap<Any?, Any>()) { opened ->
                    if (done.isActive) done.resume(if (opened) null else "VLC is not installed")
                }
            }
        }
    }

    override val canShare: Boolean = true

    override fun share(text: String) = openShareSheet(text)

    override suspend fun shareVideo(request: PlayRequest): String? {
        if (!NSFileManager.defaultManager.fileExistsAtPath(request.url)) return "This file is no longer there"
        openShareSheet(NSURL.fileURLWithPath(request.url))
        return null
    }

    @Suppress("DEPRECATION")
    private fun openShareSheet(item: Any) {
        var top = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return
        while (true) top = top.presentedViewController ?: break
        val sheet = UIActivityViewController(activityItems = listOf(item), applicationActivities = null)
        // An iPad shows it as a bubble, which needs a place to point at.
        sheet.popoverPresentationController?.sourceView = top.view
        top.presentViewController(sheet, animated = true, completion = null)
    }


    override val openDownloadsRequest: StateFlow<Boolean> get() = openDownloads
    override fun downloadsShown() {
        openDownloads.value = false
    }

    override val imageCacheDir: String get() = IosFolders.cache

    /** The folder "pictures" of the app (ios/project.yml: the same files as Android's). */
    override fun picture(name: String): ByteArray? =
        NSBundle.mainBundle.pathForResource(name, ofType = "webp", inDirectory = "pictures")?.let { NSData.dataWithContentsOfFile(it) }?.toByteArray()
    override val downloadsLocationText: String? = "Files app › On My ${UIDevice.currentDevice.model} › StreamDL"

    // The player library is LGPL: dynamically linked (its own framework in the app), and said here.
    override val licenceNotice: String =
        "Player: MobileVLCKit 3.7.5 by VideoLAN (LGPL 2.1), code.videolan.org/videolan/VLCKit. " +
            "librqbit by Igor Katson, modified (Apache 2.0). stremio-core (MIT). Kotlin, Compose Multiplatform (Apache 2.0)."

    override fun settings(name: String): KeyValueStore = UserDefaultsStore(name)

    override fun utcOffsetSeconds(epochSeconds: Long): Int =
        NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(epochSeconds.toDouble())).toInt()

    private fun createCore(): StreamCore {
        val storageKey = runCatching { Keychain.storageKey() }.getOrNull()
        coreHasStorageKey = storageKey != null
        val config = BridgeConfig(
            dataDir = IosFolders.data,
            cacheDir = IosFolders.cache,
            downloadsDir = IosFolders.downloads,
            appVersion = appVersion,
            deviceName = UIDevice.currentDevice.model,
            online = online.value,
            storageKey = storageKey,
            externalTransfers = true,
            torrents = TorrentPrefsStore(settings(TorrentPrefsStore.NAME)).load().options(),
            metered = metered,
        )
        return RustCore.create { listener -> newBridge(config, listener) }
    }

    private fun watchNetwork() {
        val monitor = nw_path_monitor_create()
        nw_path_monitor_set_update_handler(monitor) { path ->
            networks++
            val expensive = nw_path_is_expensive(path)
            if (expensive != metered) {
                metered = expensive
                appScope.launch { runCatching { CoreProvider.await().setMetered(expensive) } }
            }
            online.value = nw_path_get_status(path) == nw_path_status_satisfied
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
        this.monitor = monitor
    }

    /** iOS stops the app soon after it has left the screen, and may take its connections. */
    private fun watchScreen() {
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { _ ->
            appScope.launch { runCatching { CoreProvider.await().wokeUp() } }
        }
    }

    /** What the app downloads by itself, not through [transfers]: torrents. */
    private suspend fun watchTorrents(core: StreamCore) {
        core.events.filterIsInstance<CoreEvent.DownloadsChanged>().map { event ->
            val going = event.items.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.PREPARING }.map { it.id }
            going.isNotEmpty() && (going - core.activeTransfers().map { it.downloadId }.toSet()).isNotEmpty()
        }.distinctUntilChanged().collect { on -> withContext(Dispatchers.Main) { Awake.downloading(on) } }
    }

    private var monitor: Any? = null

    /** Counts the changes. Main thread. */
    private var networks = 0

    override fun network(): Any = networks

    /** A tap on a download notification. */
    internal fun requestDownloadsTab() {
        openDownloads.value = true
    }

    companion object {
        private var instance: IosPlatform? = null

        /**
         * Sets up the platform and the core factory, starts the network monitor and the
         * background transfers. [newBridge] is `Bridge(config, listener)` of `:corebridge` (after `initLogging`).
         * Call once, at launch, on the main thread.
         */
        fun start(newBridge: (BridgeConfig, EventListener) -> BridgeInterface, engines: VideoEngineFactory): IosPlatform {
            instance?.let { return it }
            IosFolders.create()
            val platform = IosPlatform(newBridge, engines)
            instance = platform
            Platform.current = platform
            CoreProvider.factory = platform::createCore
            platform.watchNetwork()
            platform.watchScreen()
            platform.transfers.start(appScope)
            appScope.launch {
                val core = CoreProvider.await()
                launch { platform.watchTorrents(core) }
                platform.online.collect { runCatching { core.setOnline(it) } }
            }
            return platform
        }

        /** From the app delegate: iOS relaunched the app for the transfers' session. */
        fun handleBackgroundSessionEvents(identifier: String, completion: () -> Unit) {
            val platform = instance
            if (platform == null || !identifier.endsWith(".transfers")) {
                completion()
                return
            }
            platform.transfers.handleBackgroundEvents(completion)
        }

        /** From the notification delegate: the user tapped a download notification. */
        fun openDownloads() {
            instance?.requestDownloadsTab()
        }
    }
}

/** The app's folders (created at start). */
internal object IosFolders {
    private fun dir(kind: ULong): String =
        (NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true).firstOrNull() as? String) ?: error("no folder $kind")

    val data: String by lazy { dir(NSApplicationSupportDirectory) + "/StreamDL" }
    val cache: String by lazy { dir(NSCachesDirectory) + "/StreamDL" }
    val downloads: String by lazy { dir(NSDocumentDirectory) }
    val resumeDataDir: String by lazy { "$data/transfers" }

    // Rust's layout under the downloads folder (rust/bridge/src/offline/paths.rs).
    val downloadFolders: List<String> by lazy { listOf("Movies", "Shows", ".staging", ".torrents").map { "$downloads/$it" } }

    /**
     * Creates the folders and keeps the big and the private ones out of iCloud and computer
     * backups (`NSURLIsExcludedFromBackupKey`, which covers what a folder holds): the videos in
     * Documents (gigabytes, and they can be downloaded again) and the app's data (a backup
     * restored elsewhere would not have the Keychain key that opens it). Done at every start, so a
     * folder that was removed and made again gets it back.
     */
    fun create() {
        for (path in listOf(data, cache, resumeDataDir) + downloadFolders) {
            NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
        }
        for (path in listOf(data) + downloadFolders) {
            NSURL.fileURLWithPath(path).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        }
    }
}

/** NSUserDefaults as the shared [KeyValueStore]; [group] prefixes the keys ("player.subtitle_size"). */
internal class UserDefaultsStore(private val group: String) : KeyValueStore {
    private val d = NSUserDefaults.standardUserDefaults
    private fun k(key: String) = "$group.$key"
    override fun getString(key: String): String? = d.stringForKey(k(key))
    override fun putString(key: String, value: String?) {
        if (value == null) d.removeObjectForKey(k(key)) else d.setObject(value, forKey = k(key))
    }
    override fun getBoolean(key: String, default: Boolean): Boolean = if (d.objectForKey(k(key)) == null) default else d.boolForKey(k(key))
    override fun putBoolean(key: String, value: Boolean) = d.setBool(value, forKey = k(key))
}

/** Local notifications for finished downloads ("finished-<id>"). */
internal object Notifications {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private var asked = false

    /**
     * Asks for permission once per launch, when a download starts (not at launch: the question
     * makes sense only then). iOS shows its prompt only the first time; later calls do nothing.
     */
    fun ask() {
        if (asked) return
        asked = true
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }

    fun finished(id: String, title: String?) {
        val content = UNMutableNotificationContent().apply {
            setTitle("Download finished")
            setBody(title ?: "A download is ready to watch offline.")
        }
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier("finished-$id", content, null), null)
    }

    fun cancelFinished(ids: List<String>) {
        center.removeDeliveredNotificationsWithIdentifiers(ids.map { "finished-$it" })
    }
}
