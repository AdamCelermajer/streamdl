package dev.streamdl.app.torrents

import dev.streamdl.app.bridge.DownloadItem
import dev.streamdl.app.bridge.DownloadState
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

    private fun gate(hasEngine: Boolean = true) = TorrentGate(store, hasEngine, { metered }, { told += it })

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

    @Test
    fun theNoticeComesOnceBeforeTheFirstTorrent() {
        val first = ask()
        assertEquals(TorrentQuestion.Kind.FIRST_USE, gate.question.value?.kind)
        assertFalse(first.isCompleted)
        assertTrue(told.isEmpty())
        answer(TorrentAnswer.YES)
        assertTrue(first.getCompleted())
        assertNull(gate.question.value)
        // The core knows it before the stream is asked for, and it is kept.
        assertEquals(listOf(TorrentOptions(enabled = true, accepted = true, mobileData = true)), told)
        assertEquals(TorrentPrefs(accepted = true), store.load())
        assertTrue(ask(watching = false).getCompleted())
        assertTrue(ask().getCompleted())
    }

    @Test
    fun noMeansNotNow() {
        val first = ask(watching = false)
        answer(TorrentAnswer.NO)
        assertFalse(first.getCompleted())
        assertTrue(told.isEmpty())
        // Asked again the next time.
        ask()
        assertNotNull(gate.question.value)
    }

    @Test
    fun turnedOffAndOn() {
        scope.launch { gate.turnOff() }
        // The core knows it, and it is kept.
        assertFalse(told.single().enabled)
        assertFalse(store.load().enabled)
        assertEquals("Torrents are off", gate.whyNot)
        // Nothing is asked for a stream that is not fetched (the core refuses it).
        assertFalse(gate.fetches(torrent))
        assertTrue(ask().getCompleted())
        // On again: the notice was not read yet.
        scope.launch { gate.turnOn() }
        assertEquals(TorrentQuestion.Kind.FIRST_USE, gate.question.value?.kind)
        answer(TorrentAnswer.NO)
        assertFalse(gate.enabled)
        scope.launch { gate.turnOn() }
        answer(TorrentAnswer.YES)
        assertTrue(gate.fetches(torrent))
        assertNull(gate.whyNot)
        // It is read once.
        scope.launch { gate.turnOff() }
        scope.launch { gate.turnOn() }
        assertNull(gate.question.value)
        assertTrue(gate.enabled)
    }

    /** Their torrents in the queue: Resume and Retry bring the notice. */
    @Test
    fun whoUsedAServiceIsAskedWhenADownloadGoesOn() {
        fun item(state: DownloadState, error: String?) = DownloadItem(
            id = "1", metaId = "tt1", kind = "movie", videoId = "tt1", title = "Film", subtitle = "", poster = null, state = state,
            downloadedBytes = 0, totalBytes = null, progress = 0f, speedBps = 0, etaSecs = null, error = error, streamKey = "",
        )
        fun goOn(item: DownloadItem) = scope.async { gate.afterGoingOn(listOf(item)) }
        val refused = item(DownloadState.FAILED, "Torrents are off. Turn them on in Settings")
        assertFalse(goOn(item(DownloadState.FAILED, "The server said no")).getCompleted())
        assertFalse(goOn(item(DownloadState.DOWNLOADING, null)).getCompleted())
        val no = goOn(refused)
        answer(TorrentAnswer.NO)
        assertFalse(no.getCompleted())
        val yes = goOn(refused)
        answer(TorrentAnswer.YES)
        assertTrue(yes.getCompleted())
        assertTrue(told.single().accepted)
        // Turned off in Settings: the row says so, nothing is asked.
        scope.launch { gate.turnOff() }
        assertFalse(goOn(refused).getCompleted())
    }

    @Test
    fun mobileDataIsAskedAboutEachTime() {
        scope.launch { gate.set(gate.prefs.value.copy(mobileData = false)) }
        ask()
        answer(TorrentAnswer.YES)
        metered = true
        val watch = ask()
        assertEquals(TorrentQuestion.Kind.MOBILE_DATA, gate.question.value?.kind)
        assertEquals(1_000_000_000, gate.question.value?.sizeBytes)
        answer(TorrentAnswer.NO)
        assertFalse(watch.getCompleted())
        val again = ask()
        answer(TorrentAnswer.YES)
        assertTrue(again.getCompleted())
        // A download waits for Wi-Fi instead.
        assertTrue(ask(watching = false).getCompleted())
        assertTrue(gate.waitsForWifi(torrent) && !gate.waitsForWifi(link))
        // Allowed in Settings.
        scope.launch { gate.set(gate.prefs.value.copy(mobileData = true)) }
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
        val watch = ask()
        answer(TorrentAnswer.YES)
        assertTrue(watch.getCompleted())
        assertTrue(ask().getCompleted())
        assertFalse(gate.waitsForWifi(torrent))
        assertTrue(told.all { it.mobileData })
    }

    @Test
    fun otherStreamsAndPlatformsAreNotAsked() {
        metered = true
        assertTrue(ask(link).getCompleted())
        val ios = gate(hasEngine = false)
        assertFalse(ios.enabled)
        assertTrue(ask(of = ios).getCompleted())
        assertTrue(told.isEmpty())
    }

    @Test
    fun oneQuestionAtATime() {
        val first = ask()
        val second = ask(watching = false)
        answer(TorrentAnswer.YES)
        // Answered for both.
        assertTrue(first.getCompleted() && second.getCompleted())
        assertNull(gate.question.value)
    }

    @Test
    fun aScreenThatIsLeftTakesItsQuestionAlong() {
        val first = ask()
        first.cancel()
        assertNull(gate.question.value)
        ask()
        answer(TorrentAnswer.YES)
        assertEquals(1, told.size)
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
