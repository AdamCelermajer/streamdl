package dev.streamdl.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily
import coil3.ComponentRegistry
import dev.streamdl.app.live.Listening
import dev.streamdl.app.player.PlayRequest
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Some pixels (ARGB) of a picture. */
class Sample(val width: Int, val height: Int, val pixels: IntArray)

/**
 * What the shared UI needs from the platform it runs on (docs/IOS_DESIGN.md 1.1). Android: :app's
 * `AndroidPlatform` (connectivity, JobScheduler/foreground service, notifications, Keystore,
 * PlayerActivity). iOS: :iosframework's `IosPlatform` (NWPathMonitor, background URLSession,
 * Keychain, the VLCKit player). Set once, before the UI or the core starts: [Platform.current].
 */
interface AppPlatform {
    /** "0.2.0". */
    val appVersion: String

    /** A debug build: shows the developer extras in Settings. */
    val isDebug: Boolean

    /** "Android" / "iOS": for texts that name the platform. */
    val name: String

    /** A television, worked with a remote. */
    val isTv: Boolean get() = false

    /** One of little memory or a slow processor. Fewer pictures are kept and made at a time there. It looks and moves like any other. */
    val weak: Boolean get() = false

    /** The device can decode a picture of 8K. False: another version is played in its place. Asks the device the first time. */
    val plays8K: Boolean get() = true

    /** The typeface of a television's pages; null: the system's. */
    val lettering: FontFamily? get() = null

    /** The narrow one of its titles, headings and numbers; null: the system's. */
    val posterLettering: FontFamily? get() = null

    /** A picture decoded to fit in [width] x [height] pixels, to tell its colours by; null: there is none. */
    suspend fun sample(source: String, width: Int, height: Int): Sample? = null

    /** The time of day as the device writes it. */
    fun clock(millis: Long): String = ""

    /** Inside a dialog: what is behind it stays as bright as it is. */
    @Composable
    fun Undimmed() {}

    /** A picture of nothing but shade: [alpha] has a byte for each of [width] x [height] pixels. */
    fun mask(width: Int, height: Int, alpha: ByteArray): ImageBitmap? = null

    /** Whether the device has a usable network connection right now. */
    fun isOnline(): Boolean

    /** Which network is in use: only to be compared with what this said before. null: not known. */
    fun network(): Any? = null

    /** The connectivity, now and on every change. */
    fun observeOnline(): Flow<Boolean>

    /** Whether the network in use costs money by the byte (mobile data, a phone's hotspot). Asked only with [hasTorrentEngine]. */
    fun isMetered(): Boolean = false

    /** The core can fetch torrents here. False: torrent streams cannot be used. */
    val hasTorrentEngine: Boolean get() = false

    /** Settings asks whether films may go on in a small window over other apps: there is one, but it is new here. */
    val asksForSmallWindow: Boolean get() = false

    /** Torrents are downloaded only while the app is on screen (iOS stops it otherwise). */
    val torrentsNeedApp: Boolean get() = false

    /** A download was started or resumed: keep the platform's background work running for it. */
    fun ensureDownloadsRunning()

    /** The system has stopped downloads in the background, which a setting of its own can allow. */
    val stoppedInBackground: StateFlow<Boolean> get() = NeverStopped

    /** Opens that setting; the offer is over then, until it happens again. */
    fun allowBackground() {}
    fun dismissStoppedInBackground() {}

    /** These finished downloads were deleted: their "finished" notifications go too. */
    fun cancelFinishedNotifications(downloadIds: List<String>)

    /**
     * The film at [url] is likely to be played in a moment: its server is asked for its beginning now. Only a film, never a broadcast.
     * [chosen]: somebody has pressed Play, so it is not a guess, and may cost what the film costs. Nothing is ever said of what goes
     * wrong: the player asks by itself.
     */
    fun warm(url: String, headers: Map<String, String>, chosen: Boolean = false) {}

    /** Something else is played now: the film [warm] asked for gives its connection back. Some servers allow one at a time. */
    fun cool() {}

    /** What the first film of all would have to wait for is done now. Only once. */
    fun warmPlayer() {}

    /** Opens the full-screen player. */
    fun play(request: PlayRequest)

    /** Radio, music and podcasts that go on when the app is left. Null: not on this platform, everything opens in the player. */
    val listening: Listening? get() = null

    /** The app may reach other devices at home. Used through [HomeNetwork]. */
    val homeNetworkAllowed: Boolean get() = true

    /** Asks the user for that; returns whether the app may now. */
    suspend fun askHomeNetwork(): Boolean = true

    /** What a menu calls handing a video to another app ("Open in another app"); null: not offered. */
    val otherPlayerLabel: String? get() = null

    /** [playElsewhere] takes downloaded files, too. */
    val otherPlayerTakesFiles: Boolean get() = false

    /**
     * Hands [request] to another video app, to start at [startMs] if it can. Returns what went
     * wrong, in words, or null. Called through [dev.streamdl.app.player.OtherPlayer].
     */
    suspend fun playElsewhere(request: PlayRequest, startMs: Long): String? = null

    /** [share] works here. False: a link is copied instead. */
    val canShare: Boolean get() = false

    /** Opens the system's sheet to send [text] to somebody. */
    fun share(text: String) = Unit

    /** What a menu calls [shareVideo]. */
    val shareVideoLabel: String get() = "Share"

    /**
     * Opens the system's sheet to send a downloaded video ([PlayRequest.url] is its file). A computer
     * shows the file in its folder.
     * Returns what went wrong, in words, or null.
     */
    suspend fun shareVideo(request: PlayRequest): String? = null

    /** True when a download notification asked to open the Downloads tab. */
    val openDownloadsRequest: StateFlow<Boolean>

    /** The Downloads tab was opened for [openDownloadsRequest]. */
    fun downloadsShown()

    /** A folder for the poster cache (an absolute path). */
    val imageCacheDir: String

    /** One of the app's own pictures ("welcome", "mark"), as its file is. Null: not there. Blocking. */
    fun picture(name: String): ByteArray? = null

    /** Where finished downloads are, for Settings ("Files app > On My iPhone > StreamDL"). Null: not shown. */
    val downloadsLocationText: String?

    /** The user can choose where finished downloads go. Null: not on this platform. */
    val downloadFolder: DownloadFolder? get() = null

    /** The app brings itself up to date. Null: not on this platform. */
    val updates: Updates? get() = null

    /** Licence notes of the libraries this platform ships, for Settings -> About. Null: none shown. */
    val licenceNotice: String? get() = null

    /** There is room to have the pictures of a page ready before they are scrolled to. */
    val picturesAhead: Boolean get() = false

    /** How many bytes of pictures are kept in memory. Null: a quarter of what the app may use. */
    val pictureMemory: Long? get() = null

    /** Adds to the app's image loader what this platform needs (Android: no download of a huge picture). */
    fun setUpPictures(parts: ComponentRegistry.Builder) = Unit

    /** The device's distance from UTC at a moment (seconds since 1970), in seconds: for "Today" and "Tomorrow". */
    fun utcOffsetSeconds(epochSeconds: Long): Int = 0

    /** Small key-value settings of the app (nothing secret): [name] is the group ("player"). */
    fun settings(name: String): KeyValueStore
}

/** Plain, non-secret preferences (Android SharedPreferences, iOS NSUserDefaults). */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

object Platform {
    private var platform: AppPlatform? = null

    /** The platform of this process. Set by the app at start-up, before anything else runs. */
    var current: AppPlatform
        get() = platform ?: error("Platform.current is not set: the app sets it at start-up")
        set(value) {
            platform = value
        }
}

private val processStart = TimeSource.Monotonic.markNow()

/** Milliseconds on a monotonic clock (Android's `SystemClock.elapsedRealtime` in the UI's use: differences only). */
fun monotonicMillis(): Long = processStart.elapsedNow().inWholeMilliseconds

private val NeverStopped = MutableStateFlow(false)
