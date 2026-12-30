package dev.streamdl.app.torrents

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.TorrentOptions
import dev.streamdl.app.bridge.TorrentStatus
import dev.streamdl.app.platform.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [TorrentGate]: what is asked before the app fetches a torrent itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class TorrentGateTest {
    private val values = HashMap<String, Boolean>()
    private val texts = HashMap<String, String?>()
    private val store = TorrentPrefsStore(
        object : KeyValueStore {
            override fun getString(key: String): String? = texts[key]
            override fun putString(key: String, value: String?) { texts[key] = value }
            override fun getBoolean(key: String, default: Boolean) = values[key] ?: default
            override fun putBoolean(key: String, value: Boolean) { values[key] = value }
        },
    )
    private val told = ArrayList<TorrentOptions>()
    private var metered = false
    private val gate = gate()

    // Everything runs at once, up to the question.
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private fun gate(hasEngine: Boolean = true, needsApp: Boolean = false) = TorrentGate(store, hasEngine, { metered }, { told += it }, needsApp)

    private fun stream(source: StreamSource) = StreamItem(
        id = "1", name = "1080p", description = null, source = source, filename = null, sizeBytes = 1_000_000_000, headers = emptyMap(),
        bingeGroup = null, addonUrl = "https://addon.example/manifest.json", addonName = "Addon", kind = "movie", metaId = "tt1", videoId = "tt1",
        playable = true, downloadable = true,
    )

    private val torrent = stream(StreamSource.Torrent("0123456789abcdef0123456789abcdef01234567", 0, emptyList()))
    private val link = stream(StreamSource.Url("https://files.example/v.mkv"))

    private fun ask(stream: StreamItem = torrent, watching: Boolean = true, of: TorrentGate = gate): Deferred<Boolean> =
        scope.async { of.before(stream, watching) }

    private fun answer(answer: TorrentAnswer) = assertNotNull(gate.question.value).answer(answer)

    private fun wifiOnly() = scope.launch { gate.set(TorrentPrefs(mobileData = false)) }

    @Test
    fun torrentsAreOnAndNothingIsAsked() {
        // An older version had a switch and a notice.
        values["enabled"] = false
        values["accepted"] = false
        assertEquals(TorrentOptions(enabled = true, accepted = true, mobileData = true), store.load().options())
        assertTrue(gate.fetches(torrent) && !gate.fetches(link))
        assertNull(gate.whyNot)
        metered = true
        assertTrue(ask().getCompleted() && ask(watching = false).getCompleted())
        assertNull(gate.question.value)
    }

    @Test
    fun mobileDataIsAskedAboutEachTime() {
        wifiOnly()
        assertTrue(ask().getCompleted())
        metered = true
        val watch = ask()
        assertEquals(1_000_000_000, gate.question.value?.sizeBytes)
        answer(TorrentAnswer.NO)
        assertFalse(watch.getCompleted())
        val again = ask()
        answer(TorrentAnswer.YES)
        assertTrue(again.getCompleted())
        // A download waits for Wi-Fi instead.
        assertTrue(ask(watching = false).getCompleted())
        assertTrue(gate.waitsForWifi(torrent) && !gate.waitsForWifi(link))
        scope.launch { gate.set(TorrentPrefs(mobileData = true)) }
        assertTrue(ask().getCompleted())
        assertFalse(gate.waitsForWifi(torrent))
        assertEquals(TorrentOptions(enabled = true, accepted = true, mobileData = true), told.last())
    }

    @Test
    fun mobileDataIsLikeWifiInThisRelease() {
        // An older version kept torrents to Wi-Fi, and there is no setting to change that now.
        values["mobile_data"] = false
        assertTrue(store.load().mobileData)
        metered = true
        assertTrue(ask().getCompleted())
        assertFalse(gate.waitsForWifi(torrent))
    }

    @Test
    fun otherStreamsAndPlatformsAreNotAsked() {
        metered = true
        assertTrue(ask(link).getCompleted())
        val none = gate(hasEngine = false)
        assertFalse(none.enabled)
        assertTrue(ask(of = none).getCompleted())
        assertTrue(told.isEmpty())
    }

    @Test
    fun whatIsSaidWhenADownloadBegins() {
        assertEquals("Downloading S1E2", gate.startText("S1E2", torrent))
        val iphone = gate(needsApp = true)
        assertEquals("S1E2 downloads while the app is open", iphone.startText("S1E2", torrent))
        assertEquals("Downloading S1E2", iphone.startText("S1E2", link))
        wifiOnly()
        metered = true
        assertEquals("S1E2 waits for Wi-Fi", gate.startText("S1E2", torrent))
    }

    @Test
    fun aScreenThatIsLeftTakesItsQuestionAlong() {
        wifiOnly()
        metered = true
        val first = ask()
        val second = ask()
        first.cancel()
        // The next one has its turn.
        answer(TorrentAnswer.YES)
        assertTrue(second.getCompleted())
        assertNull(gate.question.value)
    }

    @Test
    fun whatIsSaidMeanwhile() {
        assertEquals("Looking for seeders", torrentStatusText(null))
        assertEquals("Looking for seeders", torrentStatusText(TorrentStatus(found = false, people = 0, speedBps = 0, loaded = 0, ahead = 0, start = 0f, size = 0)))
        assertEquals("Waiting for seeders", torrentStatusText(TorrentStatus(found = true, people = 0, speedBps = 0, loaded = 0, ahead = 0, start = 0f, size = 0)))
        assertEquals("Connected to 1 person, 0\u00A0KB/s", torrentStatusText(TorrentStatus(found = false, people = 1, speedBps = 300, loaded = 0, ahead = 0, start = 0f, size = 0)))
        assertEquals("Connected to 12 people, 2.4\u00A0MB/s", torrentStatusText(TorrentStatus(found = true, people = 12, speedBps = 2_400_000, loaded = 0, ahead = 0, start = 0f, size = 0)))
        assertEquals(
            "Connected to 12 people, 2.4\u00A0MB/s\n34.0\u00A0MB of 2.1\u00A0GB loaded",
            torrentStatusText(TorrentStatus(found = true, people = 12, speedBps = 2_400_000, loaded = 34_000_000, ahead = 0, start = 0f, size = 2_100_000_000)),
        )
    }

    @Test
    fun theBarUntilTheFirstPicture() {
        fun at(start: Float, found: Boolean = true) = TorrentStatus(found = found, people = 3, speedBps = 0, loaded = 0, ahead = 0, start = start, size = 0)
        val bar = StartProgress().apply { resumes = false }
        assertNull(bar.next(null))
        assertNull(bar.next(at(0f, found = false)))
        assertEquals(0f, bar.next(at(0f)))
        assertEquals(0.485f, bar.next(at(0.5f))!!, 0.001f)
        assertEquals(0.485f, bar.next(null)!!, 0.001f)
        // Another place of the video: from here on, not from the beginning.
        assertEquals(0.485f, bar.next(at(0f))!!, 0.001f)
        assertEquals(0.727f, bar.next(at(0.5f))!!, 0.001f)
        assertEquals(0.97f, bar.next(at(1f))!!, 0.001f)

        val resumed = StartProgress().apply { resumes = true }
        assertEquals(0.5f, resumed.next(at(1f))!!, 0.001f)
        assertEquals(0.5f, resumed.next(at(0f))!!, 0.001f)
        assertEquals(0.97f, resumed.next(at(1f))!!, 0.001f)

        // The saved position is read after the first answer.
        val early = StartProgress()
        assertEquals(0.5f, early.next(at(1f))!!, 0.001f)
        early.resumes = false
        assertEquals(0.97f, early.next(at(1f))!!, 0.001f)
    }

    @Test
    fun theCoresOwnAddresses() {
        assertTrue(isTorrentAddress("http://127.0.0.1:40123/0123456789abcdef0123456789abcdef/7/video.mkv"))
        // Another app's server on this device, and an address that only looks like it.
        assertFalse(isTorrentAddress("http://127.0.0.1:11470/0123456789abcdef0123456789abcdef01234567/0"))
        assertFalse(isTorrentAddress("http://127.0.0.1.example:80/0123456789abcdef0123456789abcdef/7/video.mkv"))
        assertFalse(isTorrentAddress("https://files.example/v.mkv"))
        assertFalse(isTorrentAddress("/storage/emulated/0/video.mkv"))
    }
}
