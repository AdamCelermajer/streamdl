@file:OptIn(ExperimentalForeignApi::class)

package dev.streamdl.corebridge

import dev.streamdl.app.bridge.Bridge
import dev.streamdl.app.bridge.BridgeConfig
import dev.streamdl.app.bridge.CoreEvent
import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.EventListener
import dev.streamdl.app.bridge.bridgeVersion
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.posix.getenv
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// The generated Kotlin/Native bindings against the real Rust library. Runs on the iOS simulator
// in CI (:corebridge:iosSimulatorArm64Test), docs/IOS_DESIGN.md.
class BridgeTest {
    @Test
    fun bridgeVersionComesFromRust() {
        // The first call also checks the contract version and every checksum.
        assertEquals("0.1.0", bridgeVersion())
    }

    // The one Bridge of this test process (stremio-core's environment is process-global).
    @Test
    fun theWholeApiShapeWorks() = runBlocking {
        val tmp = getenv("TMPDIR")?.toKString()?.trimEnd('/') ?: "/tmp"
        val base = "$tmp/streamdl-test-${Random.nextLong().toULong()}"
        val events = Channel<CoreEvent>(Channel.UNLIMITED)
        val config = BridgeConfig(
            dataDir = "$base/data",
            cacheDir = "$base/cache",
            downloadsDir = "$base/downloads",
            appVersion = "0.0.0-test",
            deviceName = "test",
            online = false,
            storageKey = ByteArray(32) { it.toByte() },
            externalTransfers = true,
        )
        val bridge = Bridge(config, object : EventListener {
            override fun onEvent(event: CoreEvent) {
                events.trySend(event)
            }
        })
        // Async call with a String result, and an event from a Rust runtime thread.
        val greeting = withTimeout(30.seconds) { bridge.hello("ios") }
        assertEquals("Hello, ios, from Rust 0.1.0", greeting)
        val hello = withTimeout(10.seconds) {
            var e = events.receive()
            while (e !is CoreEvent.Hello) e = events.receive()
            e
        }
        assertTrue(hello.message.startsWith("event for ios from thread streamdl-rt"), "got $hello")
        // Sync calls returning records, lists, options.
        assertNull(bridge.user())
        assertTrue(bridge.addons().isNotEmpty(), "the default addons")
        assertTrue(bridge.discoverCatalogs().isNotEmpty(), "Cinemeta's catalogs")
        assertTrue(bridge.downloads().isEmpty())
        assertTrue(bridge.offlineLibrary().shows.isEmpty())
        assertEquals(0L, bridge.resumePosition("tt0000001", "tt0000001"))
        // A typed error from an async call.
        assertFailsWith<CoreException.InvalidInput> { bridge.installAddon("not an address") }
        // Strings with non-ASCII text both ways.
        assertEquals("Hello, ünï €, from Rust 0.1.0", bridge.hello("ünï €"))
        bridge.destroy()
    }
}
