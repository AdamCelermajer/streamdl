package dev.streamdl.app.platform

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import coil3.ImageLoader
import dev.streamdl.app.BuildConfig
import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.initLogging
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.RustCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.data.Connectivity
import dev.streamdl.app.data.SecureStore
import dev.streamdl.app.listen.Listen
import dev.streamdl.app.live.Listening
import dev.streamdl.app.player.OtherPlayerActivity
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerIntents
import dev.streamdl.app.torrents.TorrentPrefsStore
import dev.streamdl.app.work.DownloadNotifications
import dev.streamdl.app.work.DownloadWork
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** The Android side of the shared UI ([AppPlatform]): the app's existing platform code. */
class AndroidPlatform(private val app: Application) : AppPlatform {
    override val appVersion: String = BuildConfig.VERSION_NAME
    override val isDebug: Boolean = BuildConfig.DEBUG
    override val name: String = "Android"

    override fun isOnline(): Boolean = Connectivity.isOnline(app)
    override fun observeOnline(): Flow<Boolean> = Connectivity.observe(app)
    override fun isMetered(): Boolean = Connectivity.isMetered(app)
    override val hasTorrentEngine: Boolean = true
    override fun ensureDownloadsRunning() {
        AppStartup.appScope.launch { library.askOnce() }
        DownloadWork.ensureRunning(app)
    }
    override fun cancelFinishedNotifications(downloadIds: List<String>) = DownloadNotifications.cancelFinished(app, downloadIds)

    // An activity when one is in front (the player starts in its task), else the application.
    override fun play(request: PlayRequest) = HomeNetwork.before(request.url) { PlayerIntents.start(AppStartup.resumedActivity ?: app, request) }

    override val homeNetworkAllowed: Boolean get() = HomeNetworkPermission.allowed(app)
    override suspend fun askHomeNetwork(): Boolean = HomeNetworkPermission.ask(app)

    override val listening: Listening = Listen.of(app)

    override val otherPlayerLabel: String = "Open in another app"
    override val otherPlayerTakesFiles: Boolean = true
    override suspend fun playElsewhere(request: PlayRequest, startMs: Long): String? = OtherPlayerActivity.open(request, startMs)

    override val canShare: Boolean = true
    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        AppStartup.resumedActivity?.startActivity(Intent.createChooser(send, null))
    }

    override fun shareVideo(request: PlayRequest): String? {
        val activity = AppStartup.resumedActivity ?: return null
        val video = try {
            addressForOthers(activity, request.url)
        } catch (e: IllegalArgumentException) {
            return "This file cannot be shared"
        }
        val send = Intent(Intent.ACTION_SEND).setType(videoType(request.url)).putExtra(Intent.EXTRA_STREAM, video)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, video)
        activity.startActivity(Intent.createChooser(send, null))
        return null
    }

    override val openDownloadsRequest: StateFlow<Boolean> get() = DownloadWork.openDownloadsRequest
    override fun downloadsShown() = DownloadWork.downloadsShown()

    override val imageCacheDir: String get() = app.cacheDir.absolutePath
    override val downloadsLocationText: String? = null

    private val pickedFiles = PickedFolderFiles(app)

    /** App-specific external storage: no permission needed, removed with the app. */
    private val ownDownloads: File by lazy { File(app.getExternalFilesDir(null) ?: app.filesDir, "Downloads") }
    private val library by lazy { LibraryFolder(app, ownDownloads, pickedFiles) }
    override val downloadFolder: DownloadFolder get() = library

    override fun picture(name: String): ByteArray? = runCatching { app.assets.open("pictures/$name.webp").use { it.readBytes() } }.getOrNull()
    override val licenceNotice: String =
        "GNU GPL, version 3. Uses librqbit by Igor Katson, modified (Apache License 2.0), " +
            "stremio-core (MIT), AndroidX (Apache License 2.0), and FFmpeg through nextlib (GPL version 3)."

    override fun setUpPictures(loader: ImageLoader.Builder) {
        loader.components { add(pictureFetcher()) }
    }

    override fun settings(name: String): KeyValueStore = SharedPrefsStore(app, name)

    override fun utcOffsetSeconds(epochSeconds: Long): Int = java.util.TimeZone.getDefault().getOffset(epochSeconds * 1000) / 1000

    /** The core of this process (CoreProvider.factory): FakeCore for -PskipRust builds. */
    fun createCore(): StreamCore {
        if (BuildConfig.FAKE_CORE) return FakeCore().also { it.setTorrentOptions(torrentPrefs().options()) }
        initLogging(BuildConfig.DEBUG)
        val config = config()
        return RustCore.create { listener -> Bridge.withFolders(config, listener, pickedFiles) }
    }

    /** What Settings say about torrents. */
    private fun torrentPrefs() = TorrentPrefsStore(settings(TorrentPrefsStore.NAME)).load()

    /** The folders and settings passed to Rust at start-up. */
    private fun config(): BridgeConfig {
        return BridgeConfig(
            dataDir = app.filesDir.absolutePath,
            cacheDir = app.cacheDir.absolutePath,
            downloadsDir = ownDownloads.absolutePath,
            appVersion = BuildConfig.VERSION_NAME,
            deviceName = listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").ifBlank { "Android" },
            online = runCatching { Connectivity.isOnline(app) }.getOrDefault(true),
            storageKey = runCatching { SecureStore.storageKey(app) }.getOrNull(),
            torrents = torrentPrefs().options(),
            metered = runCatching { Connectivity.isMetered(app) }.getOrDefault(true),
            libraryDir = library.dir(),
            libraryRoots = library.roots(),
        )
    }
}

/** Android SharedPreferences as the shared [KeyValueStore]. */
class SharedPrefsStore(context: Context, name: String) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}
