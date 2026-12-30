package dev.streamdl.app.player

import dev.streamdl.app.bridge.StreamItem
import dev.streamdl.app.bridge.StreamSource
import dev.streamdl.app.bridge.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

internal fun episode(season: Int?, episode: Int?, released: String? = "2020-01-01T00:00:00Z", title: String = "Episode $episode", id: String = "tt1:$season:$episode") =
    Video(id = id, title = title, season = season, episode = episode, released = released, overview = null, thumbnail = null, watched = false, progress = 0f)

internal fun stream(source: StreamSource, group: String? = "a|1080p", addon: String = "https://one.example/manifest.json", id: String = "s", playable: Boolean = true) =
    StreamItem(
        id = id, name = null, description = null, source = source, filename = null, sizeBytes = null, headers = emptyMap(), bingeGroup = group,
        addonUrl = addon, addonName = "One", kind = "series", metaId = "tt1", videoId = "tt1:1:1", playable = playable, downloadable = playable,
    )

internal fun link(name: String) = StreamSource.Url("https://files.example/$name")

private fun torrent(hash: String, file: Int?) = StreamSource.Torrent(hash, file, emptyList())

class NextEpisodeRulesTest {
    private val now = Instant.parse("2026-06-01T12:00:00Z")

    private fun next(videos: List<Video>, current: Video, complete: Boolean = true, kind: String = "series") =
        nextEpisode(EpisodeList(videos, complete), kind, current.id, current.season, current.episode, now)

    @Test
    fun theNextNumberThenTheNextSeasonAndNoSpecials() {
        val all = listOf(episode(1, 1), episode(1, 2), episode(2, 1), episode(2, 2), episode(0, 1), episode(0, 2))
        assertEquals("tt1:1:2", next(all, all[0])?.video?.id)
        assertEquals("tt1:2:1", next(all, all[1])?.video?.id)
        assertNull(next(all, all[3]))
        // After a special comes the next special, and no season.
        assertEquals("tt1:0:2", next(all, all[4])?.video?.id)
        assertNull(next(all, all[5]))
    }

    @Test
    fun theOneBefore() {
        val e = listOf(episode(2, 2), episode(0, 1), episode(1, 10), episode(1, 9), episode(2, 1), episode(1, 9, title = "episode 9 ", id = "twice"))
        fun before(id: String) = episodeBefore(EpisodeList(e), id)?.id
        assertEquals("tt1:2:1", before("tt1:2:2"))
        assertEquals("tt1:1:10", before("tt1:2:1"))
        assertEquals("tt1:1:9", before("tt1:1:10"))
        assertNull(before("tt1:1:9"))
        assertNull(before("twice"))
        // No episode comes before a special but a special.
        assertNull(before("tt1:0:1"))
        assertNull(before("unknown"))
        val byDay = listOf(episode(null, null, "2024-03-01", id = "c"), episode(null, null, "2024-01-01", id = "a"), episode(null, null, "2024-02-01", id = "b"))
        assertEquals("b", episodeBefore(EpisodeList(byDay), "c")?.id)
        assertNull(episodeBefore(EpisodeList(byDay), "a"))
    }

    @Test
    fun theOrderOfTheAddonDoesNotMatter() {
        val e = listOf(episode(2, 2), episode(0, 1), episode(1, 10), episode(1, 9), episode(2, 1), episode(1, 11))
        assertEquals("tt1:1:10", next(e, episode(1, 9))?.video?.id)
        assertEquals("tt1:1:11", next(e, episode(1, 10))?.video?.id)
        assertEquals("tt1:2:1", next(e, episode(1, 11))?.video?.id)
    }

    @Test
    fun anEpisodeListedTwiceCountsOnceAndTwoPartsAreTwo() {
        val a = episode(1, 1, title = "Pilot", id = "a")
        val twice = episode(1, 1, title = "pilot ", id = "b")
        val two = episode(1, 2, id = "c")
        assertEquals("c", next(listOf(a, twice, two), a)?.video?.id)
        assertEquals("c", next(listOf(a, twice, two), twice)?.video?.id)
        val part2 = episode(1, 1, title = "Pilot, part 2", id = "p2")
        assertEquals("p2", next(listOf(a, part2, two), a)?.video?.id)
        assertEquals("c", next(listOf(a, part2, two), part2)?.video?.id)
        // The same id with another name is the same video.
        assertEquals("c", next(listOf(a, a.copy(title = "Pilot HD"), two), a)?.video?.id)
    }

    @Test
    fun noSeasonNumbers() {
        val e = listOf(episode(null, 2), episode(null, 1), episode(null, 3))
        assertEquals("tt1:null:2", next(e, e[1])?.video?.id)
        assertEquals("tt1:null:3", next(e, e[0])?.video?.id)
        assertNull(next(e, e[2]))
    }

    @Test
    fun noNumbersAtAllGoByDateOrElseAsListed() {
        val newestFirst = listOf(
            episode(null, null, "2024-03-01", id = "c"), episode(null, null, "2024-02-01", id = "b"), episode(null, null, "2024-01-01", id = "a"),
        )
        assertEquals("b", next(newestFirst, newestFirst[2])?.video?.id)
        assertNull(next(newestFirst, newestFirst[0]))
        val listed = listOf(episode(null, null, null, id = "x"), episode(null, null, "2024-01-01", id = "y"), episode(1, 1))
        assertEquals("y", next(listed, listed[0])?.video?.id)
        assertNull(next(listed, listed[1]))
    }

    @Test
    fun theCurrentEpisodeIsFoundByItsNumberToo() {
        val e = listOf(episode(1, 1), episode(1, 2))
        assertEquals("tt1:1:2", nextEpisode(EpisodeList(e), "series", "another id", 1, 1, now)?.video?.id)
        assertNull(nextEpisode(EpisodeList(e), "series", "another id", null, null, now))
        assertNull(nextEpisode(EpisodeList(e), "series", "another id", 4, 4, now))
    }

    @Test
    fun notOutYet() {
        val first = episode(1, 1)
        val soon = episode(1, 2, "2026-06-01T18:00:00Z")
        assertNull(next(listOf(first, soon), first))
        // It is not jumped over either.
        assertNull(next(listOf(first, soon, episode(1, 3)), first))
        assertEquals("tt1:1:2", next(listOf(first, episode(1, 2, "2026-06-01T11:00:00Z")), first)?.video?.id)
        // No date: it may be out. A date nobody can read counts as none.
        assertEquals(true, next(listOf(first, episode(1, 2, null)), first)?.undated)
        assertEquals(true, next(listOf(first, episode(1, 2, "soon")), first)?.undated)
        assertEquals(false, next(listOf(first.copy(released = null), episode(1, 2, null)), first)?.undated)
        assertEquals(false, next(listOf(first, episode(1, 2)), first)?.undated)
    }

    @Test
    fun moviesAndChannelsHaveNoNextEpisode() {
        val e = listOf(episode(1, 1), episode(1, 2))
        for (kind in listOf("movie", "channel", "tv")) assertNull(next(e, e[0], kind = kind))
        assertNotNull(next(e, e[0], kind = "anime"))
        assertNull(next(e.take(1), e[0]))
    }

    @Test
    fun onlyTheDownloadsAreKnown() {
        val saved = listOf(episode(1, 1), episode(1, 2), episode(1, 4), episode(2, 1))
        assertEquals(false, next(saved, saved[0], complete = false)?.skips)
        assertEquals(true, next(saved, saved[1], complete = false)?.skips)
        // Nobody knows whether season 1 has more.
        assertEquals(true, next(saved, saved[2], complete = false)?.skips)
        assertEquals(false, next(saved, saved[1])?.skips)
    }

    @Test
    fun theSameAddonAndGroup() {
        val current = stream(link("e1"))
        val other = stream(link("x"), addon = "https://two.example/manifest.json", id = "other addon")
        val quality = stream(link("y"), group = "a|720p", id = "other quality")
        val broken = stream(link("z"), id = "not playable", playable = false)
        val good = stream(link("e2"), id = "good")
        assertEquals("good", pickNextStream(listOf(other, quality, broken, good, stream(link("e2b"), id = "later")), current)?.id)
        assertNull(pickNextStream(listOf(other, quality, broken), current))
        // No group says nothing about the source: never a match.
        assertNull(pickNextStream(listOf(stream(link("e2"), group = null)), stream(link("e1"), group = null)))
        assertNull(pickNextStream(listOf(stream(link("e2"), group = "")), stream(link("e1"), group = "")))
    }

    @Test
    fun theSameTorrentFirstAndNeverTheSameFile() {
        val current = stream(torrent("aa", 3))
        val another = stream(torrent("bb", 0), id = "another torrent")
        val season = stream(torrent("aa", 4), id = "same torrent")
        assertEquals("same torrent", pickNextStream(listOf(another, season), current)?.id)
        assertEquals("another torrent", pickNextStream(listOf(stream(torrent("aa", 3), id = "same file"), another), current)?.id)
        assertNull(pickNextStream(listOf(stream(link("e1"))), stream(link("e1"))))
    }

    @Test
    fun creditsByTheirChapter() {
        val length = 1_440_000L
        fun at(vararg chapters: Pair<Long, String?>) = creditsStart(chapters.map { Chapter(it.first, it.second) }, length)
        assertEquals(1_300_000, at(0L to "Opening Credits", 90_000L to "Part A", 1_300_000L to "End Credits"))
        assertEquals(1_300_000, at(0L to "OP", 1_300_000L to "ED", 1_400_000L to "Preview"))
        assertEquals(1_300_000, at(1_300_000L to "Chapter 7: Credits"))
        assertEquals(1_300_000, at(1_400_000L to "Next episode", 1_300_000L to "Ending 2"))
        // Something comes after them.
        assertNull(at(1_300_000L to "ED", 1_390_000L to "Part C"))
        assertNull(at(1_200_000L to "Credits", 1_300_000L to "Post-credits scene"))
        assertNull(at(1_200_000L to "Credits", 1_300_000L to null))
        // Scenes, not credits.
        assertNull(at(1_300_000L to "Happy Ending"))
        assertNull(at(1_300_000L to "Ed's house"))
        assertNull(at(0L to "Chapter 1", 1_300_000L to "Chapter 7"))
        // Too early to be the closing ones.
        assertNull(at(60_000L to "Credits"))
        assertNull(creditsStart(listOf(Chapter(10, "Credits")), 0))
        // The end mark of some files is no scene.
        assertEquals(1_300_000, at(1_300_000L to "Credits", 1_439_000L to "End"))
    }

    @Test
    fun introByItsChapter() {
        val length = 1_440_000L
        fun at(vararg chapters: Pair<Long, String?>) = introOf(chapters.map { Chapter(it.first, it.second) }, length)
        for (name in listOf("Intro", "OP", "Opening", "Opening Credits", "Main Title", "Main Titles", "Title Sequence", "Theme Song", "Chapter 2: Opening", "02 - Intro", "OP1", "OP - A Song", "Intro Credits")) {
            assertEquals(60_000L until 150_000L, at(0L to "Scene", 60_000L to name, 150_000L to "Part A"), name)
        }
        // In any order, and from the very start.
        assertEquals(0L until 90_000L, at(90_000L to null, 0L to "Intro"))
        // Beside a clearer name, "Intro" and "Opening" are the scene before the titles.
        assertEquals(60_000L until 150_000L, at(0L to "Intro", 60_000L to "OP", 150_000L to "Part A"))
        assertEquals(60_000L until 150_000L, at(0L to "Opening", 60_000L to "Opening Credits", 150_000L to "Part A"))
        // Scenes.
        for (name in listOf("Chapter 2", null, "Prologue", "Cold Open", "Opening the door", "Introductions", "Op. 27", "Operation", "Credits", "End Credits", "Ending Theme", "Title")) {
            assertNull(at(0L to "Scene", 60_000L to name, 150_000L to "Part A"), name)
        }
        // Too long, too short, too late, without an end.
        assertNull(at(0L to "Opening", 400_000L to "Part A"))
        assertNull(at(0L to "Intro", 2_000L to "Part A"))
        assertNull(at(1_200_000L to "OP", 1_290_000L to "Part C"))
        assertNull(at(0L to "Part A", 60_000L to "OP"))
        assertNull(introOf(listOf(Chapter(0, "OP"), Chapter(90_000, null)), 0))
    }

    @Test
    fun skipIntroButton() {
        val skip = SkipIntro()
        val length = 1_440_000L
        skip.onPosition(61_000, length)
        assertFalse(skip.offered)
        skip.onChapters(listOf(Chapter(0, "Scene"), Chapter(60_000, "OP"), Chapter(150_000, "Part A")))
        skip.onPosition(59_000, length)
        assertFalse(skip.offered)
        skip.onPosition(60_100, length)
        assertTrue(skip.offered && skip.fresh)
        skip.onPosition(71_000, length)
        assertTrue(skip.offered && !skip.fresh)
        assertEquals(150_000, skip.skip())
        assertNull(skip.skip())
        // Still on its way there, then there.
        skip.onPosition(71_200, length)
        assertFalse(skip.offered)
        skip.onPosition(150_000, length)
        assertFalse(skip.offered)
        // Back into it by hand: offered again, but not for its last moment.
        skip.onPosition(149_000, length)
        assertFalse(skip.offered)
        skip.onPosition(100_000, length)
        assertTrue(skip.offered)
        // The next episode has other chapters.
        skip.reset()
        assertFalse(skip.offered)
        skip.onPosition(100_000, length)
        assertFalse(skip.offered)
    }

    @Test
    fun whenItIsOffered() {
        // By the length: 45 s at most, 15 s at least, never more than a third.
        assertEquals(NextUpTiming(3_600_000 - 45_000, null), nextUpTiming(3_600_000, null))
        assertEquals(NextUpTiming(1_200_000 - 24_000, null), nextUpTiming(1_200_000, null))
        assertEquals(NextUpTiming(300_000 - 15_000, null), nextUpTiming(300_000, null))
        assertEquals(NextUpTiming(20_000, null), nextUpTiming(30_000, null))
        assertEquals(NextUpTiming(1_300_000, 1_310_000), nextUpTiming(1_440_000, 1_300_000))
        // Credits shorter than the countdown: at the end.
        assertEquals(NextUpTiming(1_435_000, null), nextUpTiming(1_440_000, 1_435_000))
        assertNull(nextUpTiming(0, null))
        assertNull(nextUpTiming(-1, 5))
    }

    @Test
    fun theCountdownFollowsTheSpeed() {
        assertEquals(10, secondsLeft(0, 10_000, 1f))
        assertEquals(5, secondsLeft(0, 10_000, 2f))
        assertEquals(1, secondsLeft(9_900, 10_000, 1f))
        assertEquals(0, secondsLeft(12_000, 10_000, 1f))
        assertEquals(10, secondsLeft(0, 10_000, 0f))
    }

    @Test
    fun askedAfterManyInARow() {
        val watching = StillWatching(limit = 3)
        repeat(2) { watching.startedByItself() }
        assertFalse(watching.mustAsk)
        watching.startedByItself()
        assertTrue(watching.mustAsk)
        watching.touched()
        assertFalse(watching.mustAsk)
    }
}
