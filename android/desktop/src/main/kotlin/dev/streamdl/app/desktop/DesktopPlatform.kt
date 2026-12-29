package dev.streamdl.app.desktop

import coil3.ComponentRegistry
import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.initLogging
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.RustCore
import dev.streamdl.app.core.SampleFilms
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.desktop.player.FilmBytes
import dev.streamdl.app.desktop.update.Installation
import dev.streamdl.app.desktop.update.Updater
import dev.streamdl.app.platform.AppPlatform
import dev.streamdl.app.platform.DownloadFolder
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.PictureDecoder
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.pictureFetcher
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.isWebLink
import dev.streamdl.app.player.sanitizeHeaders
import dev.streamdl.app.torrents.isTorrentAddress
import dev.streamdl.app.torrents.TorrentPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.io.File
import java.util.TimeZone

/** Work that outlives a screen. */
internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** The desktop side of the shared UI ([AppPlatform]). */
internal class DesktopPlatform : AppPlatform {
    override val appVersion: String = System.getProperty("jpackage.app-version") ?: "0.0.0"
    override val isDebug: Boolean = false
    override val name: String = when (Os.current) {
        Os.WINDOWS -> "Windows"
        Os.MAC -> "macOS"
        Os.LINUX -> "Linux"
    }

    // (Asked at once by [start]; whoever needs it before it is there waits for it.)
    private val online by lazy { MutableStateFlow(Network.connected()) }
    override fun isOnline(): Boolean = online.value
    override fun observeOnline(): Flow<Boolean> = online

    override val hasTorrentEngine: Boolean = true

    val downloads = DownloadWatch()

    // Downloads run in this process, and it goes on as long as they do (Main.kt).
    override fun ensureDownloadsRunning() = Unit
    override fun cancelFinishedNotifications(downloadIds: List<String>) = Unit

    /** What is played now; the window shows it. */
    val playing = MutableStateFlow<PlayRequest?>(null)

    /** The window is open and not minimised. */
    val inSight = MutableStateFlow(true)

    /** The player says when it is paused: then the screen may go dark. */
    val paused = MutableStateFlow(false)

    override fun warm(url: String, headers: Map<String, String>, chosen: Boolean) {
        // (Not beside a film that plays: some servers allow one connection.)
        if (playing.value == null && isWebLink(url) && !isTorrentAddress(url)) FilmBytes.warm(url, sanitizeHeaders(headers))
    }

    override fun cool() {
        if (playing.value == null) FilmBytes.forget()
    }

    override fun play(request: PlayRequest) {
        playing.value = request
    }

    // A link is copied, and a video shown where it lies: from there it goes anywhere.
    override val shareVideoLabel: String = if (Os.current == Os.MAC) "Show in Finder" else "Show in folder"
    // (A disk that has gone to sleep, or a server that is away, takes its time to say so.)
    override suspend fun shareVideo(request: PlayRequest): String? = withContext(Dispatchers.IO) { LibraryFolder.show(File(request.url)) }

    override val openDownloadsRequest = MutableStateFlow(false)
    override fun downloadsShown() {
        openDownloadsRequest.value = false
    }

    override val imageCacheDir: String get() = Folders.cache.path
    override fun picture(name: String): ByteArray? = javaClass.getResourceAsStream("/pictures/$name.webp")?.use { it.readBytes() }
    override val downloadsLocationText: String? = null

    /** The app's window, for the dialogs of the system. */
    var window: Frame? = null
    private val library = LibraryFolder(settings("library"), Folders.downloads, Folders.unfinished) { start -> pickFolder(window, start) }
    override val downloadFolder: DownloadFolder get() = library

    /** Only in what people get: not where it was built from its source, and not in tests. */
    override val updates: Updater? = System.getProperty("jpackage.app-path")?.takeIf { Folders.all == null && !Check.wanted }?.let { program ->
        Updater.system()?.let { Updater(appVersion, it, Installation.of(File(program)), Folders.data.resolve("update"), appScope, quit = AppWindow::quit) }
    }

    override val licenceNotice: String =
        "GNU GPL, version 3. Uses mpv and FFmpeg (LGPL), Java (GPL 2, Classpath Exception), librqbit by Igor Katson, modified, Compose and JNA " +
            "(Apache 2.0), stremio-core (MIT), Skia (BSD). Licences: " +
            when (Os.current) {
                Os.MAC -> "StreamDL.app/Contents/app/resources/licenses"
                Os.WINDOWS -> "app\\resources\\licenses"
                Os.LINUX -> "/opt/StreamDL/lib/app/resources/licenses"
            }

    // (They are not in Java's memory, of which a quarter would be little.)
    override val pictureMemory: Long get() = (if (Memory.isShort) 125L else 320L) shl 20

    override fun setUpPictures(parts: ComponentRegistry.Builder) {
        parts.add(OnlyPictures)
        parts.add(SpentPictures)
        parts.add(pictureFetcher())
        parts.add(PictureDecoder.Factory)
    }

    override fun settings(name: String): KeyValueStore = FileSettings.of(name)
    override fun utcOffsetSeconds(epochSeconds: Long): Int = TimeZone.getDefault().getOffset(epochSeconds * 1000) / 1000

    private fun createCore(): StreamCore {
        val torrents = TorrentPrefsStore(settings(TorrentPrefsStore.NAME)).load().options()
        // ("pin": as a start in a profile that has one.)
        val sample = System.getProperty("streamdl.fake")
        if (sample != null) return FakeCore(SampleFilms.of(System.getProperty("streamdl.sample"))).also {
            it.setTorrentOptions(torrents)
            if (sample == "pin") it.startWithPin()
        }
        System.setProperty("uniffi.component.stremio_bridge.libraryOverride", Folders.library("stremio_bridge"))
        for (folder in listOf(Folders.data, Folders.cache)) folder.mkdirs()
        initLogging(false)
        val config = BridgeConfig(
            dataDir = Folders.data.path,
            cacheDir = Folders.cache.path,
            downloadsDir = library.unfinished().path,
            appVersion = appVersion,
            deviceName = "StreamDL on $name",
            online = online.value,
            storageKey = testKey ?: StorageKey.get(),
            torrents = torrents,
            libraryDir = library.dir(),
            libraryRoots = library.roots(),
        )
        return RustCore.create { listener -> Bridge(config, listener).also { bridge = it } }
    }

    @Volatile
    private var bridge: Bridge? = null

    /** Downloads stop with their progress saved, to go on at the next start. The core is gone afterwards. */
    fun closeCore() {
        bridge?.close()
    }

    /** `-Dstreamdl.key=<64 hex digits>`: for tests on a system without a place for keys. */
    private val testKey = System.getProperty("streamdl.key")?.hexToByteArray()

    /**
     * Nobody tells when the network comes or goes. It is looked for often while something waits for it, seldom while it is
     * there, and not at all while the window is out of sight and nothing goes on.
     */
    private suspend fun watchNetwork(core: StreamCore) {
        val needed = combine(inSight, downloads.active, playing) { inSight, downloading, video -> inSight || downloading || video != null }
        while (true) {
            delay(if (online.value && !downloads.active.value) 15_000 else 3_000)
            needed.first { it }
            val now = Network.connected()
            if (now == online.value) continue
            online.value = now
            runCatching { core.setOnline(now) }
        }
    }

    companion object {
        /** Before any UI. */
        fun start(): DesktopPlatform {
            val platform = DesktopPlatform()
            Platform.current = platform
            appScope.launch(Dispatchers.IO) { platform.isOnline() }
            CoreProvider.factory = platform::createCore
            appScope.launch { platform.downloads.active.collect(Awake::downloading) }
            appScope.launch { combine(platform.playing, platform.paused) { video, paused -> video != null && !paused }.collect(Awake::watching) }
            appScope.launch(Dispatchers.IO) {
                val core = CoreProvider.await()
                launch { platform.watchNetwork(core) }
                launch { platform.downloads.run(core, appScope) }
            }
            return platform
        }
    }
}
