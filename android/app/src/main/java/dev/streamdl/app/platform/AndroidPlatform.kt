package dev.streamdl.app.platform

import android.app.ActivityManager
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogWindowProvider
import androidx.datastore.preferences.core.edit
import coil3.ComponentRegistry
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import dev.streamdl.app.BuildConfig
import dev.streamdl.app.R
import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.initLogging
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.RustCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.data.AppStartup
import dev.streamdl.app.data.Connectivity
import dev.streamdl.app.data.SecureStore
import dev.streamdl.app.data.traced
import dev.streamdl.app.listen.Listen
import dev.streamdl.app.live.Listening
import dev.streamdl.app.player.OtherPlayerActivity
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.PlayerIntents
import dev.streamdl.app.player.WarmFilms
import dev.streamdl.app.player.filmLink
import dev.streamdl.app.player.sanitizeHeaders
import dev.streamdl.app.player.plays8K as devicePlays8K
import dev.streamdl.app.player.warmPlayer as getPlayerReady
import dev.streamdl.app.torrents.TorrentPrefsStore
import dev.streamdl.app.ui.common.imageModel
import dev.streamdl.app.work.DownloadDiary
import dev.streamdl.app.work.DownloadNotifications
import dev.streamdl.app.work.DownloadWork
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Android side of the shared UI ([AppPlatform]): the app's existing platform code. */
class AndroidPlatform(private val app: Application) : AppPlatform {
    override val appVersion: String = BuildConfig.VERSION_NAME
    override val isDebug: Boolean = BuildConfig.DEBUG
    override val name: String = "Android"
    override val isTv: Boolean = isTelevision(app)

    /** (One of 2 GB says a little less, one of 3 GB more. Those that run 32-bit apps only are the slow ones.) */
    override val weak: Boolean = isTv && app.getSystemService(ActivityManager::class.java).let { system ->
        system.isLowRamDevice || ActivityManager.MemoryInfo().also(system::getMemoryInfo).totalMem < 2_200_000_000 || Build.SUPPORTED_64_BIT_ABIS.isEmpty()
    }

    override val plays8K: Boolean by lazy { devicePlays8K(app) }

    override suspend fun sample(source: String, width: Int, height: Int): Sample? = withContext(Dispatchers.IO) {
        // Under a name of its own: it must not take the place of the full picture in memory.
        val request = ImageRequest.Builder(app).data(imageModel(source)).size(width, height).precision(Precision.EXACT).allowHardware(false).memoryCacheKey("sample|$width|$source").build()
        val image = (SingletonImageLoader.get(app).execute(request) as? SuccessResult)?.image ?: return@withContext null
        val bitmap = image.toBitmap()
        Sample(bitmap.width, bitmap.height, IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) })
    }

    override fun mask(width: Int, height: Int, alpha: ByteArray): ImageBitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8).apply { copyPixelsFromBuffer(ByteBuffer.wrap(alpha)) }.asImageBitmap()

    override fun clock(millis: Long): String = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date(millis))

    @Composable
    override fun Undimmed() {
        val view = LocalView.current
        LaunchedEffect(view) { (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f) }
    }

    override val lettering: FontFamily? by lazy { if (isTv) family(R.font.albertsans, 400, 500, 600, 700) else null }
    override val posterLettering: FontFamily? by lazy { if (isTv) family(R.font.alumnisans, 400, 500, 600, 700, 800) else null }

    /** Both files hold every weight. */
    @OptIn(ExperimentalTextApi::class)
    private fun family(file: Int, vararg weights: Int) = FontFamily(weights.map { Font(file, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

    override fun isOnline(): Boolean = Connectivity.isOnline(app)

    override fun network(): Any? = Connectivity.network(app)
    override fun observeOnline(): Flow<Boolean> = Connectivity.observe(app)
    override fun isMetered(): Boolean = Connectivity.isMetered(app)
    override val hasTorrentEngine: Boolean = true
    override fun ensureDownloadsRunning() {
        AppStartup.appScope.launch { library.askOnce() }
        DownloadWork.ensureRunning(app)
    }
    override val stoppedInBackground: StateFlow<Boolean> get() = DownloadDiary.stoppedInBackground
    override fun allowBackground() = DownloadDiary.openSetting(app)
    override fun dismissStoppedInBackground() = DownloadDiary.dismissOffer(app)
    override fun cancelFinishedNotifications(downloadIds: List<String>) = DownloadNotifications.cancelFinished(app, downloadIds)

    override fun warm(url: String, headers: Map<String, String>, chosen: Boolean) {
        // (Without it the player asks by itself.)
        runCatching {
            // One the core does not read: its player does not send away what waits here.
            if (filmLink(url, sanitizeHeaders(headers)) == null) WarmFilms.cool()
            // Not beside something that plays, in the small window or as sound: some servers allow one connection at a time.
            else if (!AppStartup.areTwoVisible && listening.state.value?.playing != true) WarmFilms.warm(app, url, headers, chosen)
        }
    }

    override fun cool() = WarmFilms.cool()

    override fun warmPlayer() = getPlayerReady(app)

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

    override suspend fun shareVideo(request: PlayRequest): String? {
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
            "stremio-core (MIT), AndroidX (Apache License 2.0), nextlib (GPL version 3), FFmpeg (LGPL version 2.1, modified) and dav1d (BSD)." +
            if (isTv) " The typefaces are Alumni Sans and Albert Sans (SIL Open Font License 1.1)." else ""

    private val memory: Long by lazy { ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem }

    // (More than 3 GB: Android itself says less than what is printed on the box.)
    override val picturesAhead: Boolean by lazy { !isTv && memory > 3L shl 30 }

    // Pictures do not count to what Android lets an app use: more where there is plenty.
    override val pictureMemory: Long? get() = (160L shl 20).takeIf { !isTv && memory > 5L shl 30 }

    override fun setUpPictures(parts: ComponentRegistry.Builder) {
        parts.add(pictureFetcher())
    }

    override fun settings(name: String): KeyValueStore = SharedPrefsStore(app, name)

    override fun utcOffsetSeconds(epochSeconds: Long): Int = java.util.TimeZone.getDefault().getOffset(epochSeconds * 1000) / 1000

    /** The core of this process (CoreProvider.factory): FakeCore for -PskipRust builds. */
    fun createCore(): StreamCore {
        if (BuildConfig.FAKE_CORE) return FakeCore().also { it.setTorrentOptions(torrentPrefs().options()) }
        // (The Keystore takes its time, and the library is loaded meanwhile.)
        val key = FutureTask { traced("StreamDL key") { SecureStore.storageKey(app) } }
        thread(name = "StreamDL:key") { key.run() }
        traced("StreamDL library") { initLogging(BuildConfig.DEBUG) }
        val config = config(key)
        return traced("StreamDL core") { RustCore.create { listener -> Bridge.withFolders(config, listener, pickedFiles) } }
    }

    private fun torrentPrefs() = TorrentPrefsStore(settings(TorrentPrefsStore.NAME)).load()

    /** The folders and settings passed to Rust at start-up. */
    private fun config(storageKey: Future<ByteArray?>): BridgeConfig {
        return BridgeConfig(
            dataDir = app.filesDir.absolutePath,
            cacheDir = app.cacheDir.absolutePath,
            downloadsDir = ownDownloads.absolutePath,
            appVersion = BuildConfig.VERSION_NAME,
            deviceName = listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").ifBlank { "Android" },
            online = runCatching { Connectivity.isOnline(app) }.getOrDefault(true),
            storageKey = runCatching { storageKey.get() }.getOrNull(),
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
