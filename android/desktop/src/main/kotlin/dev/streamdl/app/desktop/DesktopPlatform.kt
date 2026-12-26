package dev.streamdl.app.desktop

import coil3.ComponentRegistry
import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.initLogging
import dev.streamdl.app.core.CoreProvider
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.core.RustCore
import dev.streamdl.app.core.StreamCore
import dev.streamdl.app.platform.AppPlatform
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.platform.Platform
import dev.streamdl.app.platform.pictureFetcher
import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.torrents.TorrentPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.NetworkInterface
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

    private val online = MutableStateFlow(connected())
    override fun isOnline(): Boolean = online.value
    override fun observeOnline(): Flow<Boolean> = online

    override val hasTorrentEngine: Boolean = true

    // Downloads run in this process as long as it does.
    override fun ensureDownloadsRunning() = Unit
    override fun cancelFinishedNotifications(downloadIds: List<String>) = Unit

    /** What is played now; the window shows it. */
    val playing = MutableStateFlow<PlayRequest?>(null)

    override fun play(request: PlayRequest) {
        playing.value = request
    }

    override val openDownloadsRequest: StateFlow<Boolean> = MutableStateFlow(false)
    override fun downloadsShown() = Unit

    override val imageCacheDir: String get() = Folders.cache.path
    override fun picture(name: String): ByteArray? = javaClass.getResourceAsStream("/pictures/$name.webp")?.use { it.readBytes() }
    override val downloadsLocationText: String = Folders.downloads.path
    override fun setUpPictures(parts: ComponentRegistry.Builder) {
        parts.add(pictureFetcher())
    }

    override fun settings(name: String): KeyValueStore = FileSettings.of(name)
    override fun utcOffsetSeconds(epochSeconds: Long): Int = TimeZone.getDefault().getOffset(epochSeconds * 1000) / 1000

    private fun createCore(): StreamCore {
        val torrents = TorrentPrefsStore(settings(TorrentPrefsStore.NAME)).load().options()
        if (System.getProperty("streamdl.fake") == "true") return FakeCore().also { it.setTorrentOptions(torrents) }
        System.setProperty("uniffi.component.stremio_bridge.libraryOverride", Folders.library("stremio_bridge"))
        for (folder in listOf(Folders.data, Folders.cache, Folders.downloads)) folder.mkdirs()
        initLogging(false)
        val config = BridgeConfig(
            dataDir = Folders.data.path,
            cacheDir = Folders.cache.path,
            downloadsDir = Folders.downloads.path,
            appVersion = appVersion,
            deviceName = "StreamDL on $name",
            online = online.value,
            storageKey = StorageKey.get(),
            torrents = torrents,
        )
        return RustCore.create { listener -> Bridge(config, listener) }
    }

    private suspend fun watchNetwork() {
        val core = CoreProvider.await()
        while (true) {
            delay(3000)
            val now = connected()
            if (now == online.value) continue
            online.value = now
            runCatching { core.setOnline(now) }
        }
    }

    private fun connected(): Boolean = runCatching {
        NetworkInterface.networkInterfaces().anyMatch { n -> n.isUp && !n.isLoopback && n.inetAddresses().anyMatch { !it.isLinkLocalAddress } }
    }.getOrDefault(true)

    companion object {
        /** Before any UI. */
        fun start(): DesktopPlatform {
            val platform = DesktopPlatform()
            Platform.current = platform
            CoreProvider.factory = platform::createCore
            appScope.launch(Dispatchers.IO) { platform.watchNetwork() }
            return platform
        }
    }
}
