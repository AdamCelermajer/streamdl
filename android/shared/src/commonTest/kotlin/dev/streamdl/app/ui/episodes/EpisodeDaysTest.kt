package dev.streamdl.app.ui.episodes

import dev.streamdl.app.bridge.CalendarEpisode
import dev.streamdl.app.bridge.PosterShape
import dev.streamdl.app.bridge.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class EpisodeDaysTest {
    private val now = Instant.parse("2026-12-23T12:00:00Z")
    private val utc = UtcOffset { 0 }

    private fun episode(show: String, n: Int, released: String, watched: Boolean = false, season: Int? = 1) = CalendarEpisode(
        metaId = show, kind = "series", name = show, poster = null, posterShape = PosterShape.POSTER, videoId = "$show:$season:$n",
        title = "Part $n", season = season, episode = n, released = released, thumbnail = null, watched = watched,
    )

    private fun label(date: String) = dayLabel(localDay(Instant.parse("${date}T00:00:00Z"), utc), localDay(now, utc))

    @Test
    fun daysAreSaidAsPeopleSayThem() {
        assertEquals(listOf("Yesterday", "Today", "Tomorrow"), listOf("2026-12-22", "2026-12-23", "2026-12-24").map(::label))
        assertEquals("Fri 25 Dec", label("2026-12-25"))
        assertEquals("Mon 21 Dec", label("2026-12-21"))
        assertEquals("Fri 1 Jan 2027", label("2027-01-01"))
        assertEquals("Sat 29 Feb 2020", label("2020-02-29"))
        assertEquals("Wed 31 Dec 1969", label("1969-12-31"))
    }

    @Test
    fun theDayIsTheDevicesNotUtcs() {
        // 9 pm on the 22nd in New York.
        val at = Instant.parse("2026-12-23T02:00:00Z")
        assertEquals("Today", dayLabel(localDay(at, utc), localDay(now, utc)))
        assertEquals("today", releaseDay(at, now, utc))
        assertEquals(label("2027-03-01"), releaseDay(Instant.parse("2027-03-01T00:00:00Z"), now, utc))
        val newYork = UtcOffset { -5 * 3600 }
        assertEquals("Yesterday", dayLabel(localDay(at, newYork), localDay(now, newYork)))
        val auckland = UtcOffset { 13 * 3600 }
        assertEquals("Tomorrow", dayLabel(localDay(Instant.parse("2026-12-24T12:00:00Z"), auckland), localDay(now, auckland)))
    }

    @Test
    fun outAndComingGoByDay() {
        val all = listOf(
            episode("a", 1, "2026-12-20T01:00:00Z"), episode("a", 2, "2026-12-23T01:00:00Z"), episode("b", 1, "2026-12-23T02:00:00Z"),
            episode("a", 3, "2026-12-23T20:00:00Z"), episode("b", 2, "2026-12-30T02:00:00Z"), episode("c", 1, "soon"),
        )
        val out = episodeDays(all, out = true, now, utc)
        assertEquals(listOf("Today", "Sun 20 Dec"), out.map { it.label })
        assertEquals(listOf("a:1:2", "b:1:1"), out[0].episodes.map { it.videoId })
        // Today, but only this evening.
        val coming = episodeDays(all, out = false, now, utc)
        assertEquals(listOf("Today" to "a:1:3", "Wed 30 Dec" to "b:1:2"), coming.map { it.label to it.episodes.single().videoId })
    }

    @Test
    fun theRowHasOneCardPerSeriesAndSide() {
        val all = listOf(
            // A whole season at once.
            episode("season", 1, "2026-12-18T08:00:00Z", watched = true), episode("season", 2, "2026-12-18T08:00:00Z"),
            episode("season", 3, "2026-12-18T08:00:00Z"), episode("season", 4, "2026-12-18T08:00:00Z"),
            // Weekly.
            episode("weekly", 7, "2026-12-15T08:00:00Z", watched = true), episode("weekly", 8, "2026-12-22T08:00:00Z"),
            episode("weekly", 9, "2026-12-29T08:00:00Z"), episode("weekly", 10, "2027-01-05T08:00:00Z"),
            // Too long ago, a special, too far ahead.
            episode("old", 1, "2026-12-01T08:00:00Z"), episode("special", 1, "2026-12-22T08:00:00Z", season = 0),
            episode("far", 1, "2027-06-01T08:00:00Z"),
        )
        val cards = episodeCards(all, now, utc)
        assertEquals(listOf("weekly:1:8", "season:1:2", "weekly:1:9"), cards.map { it.episode.videoId })
        assertEquals(listOf("Yesterday", "Fri 18 Dec", "Tue 29 Dec"), cards.map { it.day })
        assertEquals(listOf(0, 2, 0), cards.map { it.more })
        assertEquals(listOf(true, true, false), cards.map { it.out })
    }

    private fun video(season: Int, n: Int, watched: Boolean, released: String? = "2020-01-01T00:00:00Z") =
        Video(id = "$season:$n", title = "", season = season, episode = n, released = released, overview = null, thumbnail = null, watched = watched, progress = 0f)

    @Test
    fun aSeriesGoesOnAfterTheLastWatchedEpisode() {
        fun next(vararg videos: Video) = nextToWatch(videos.toList(), now)?.id
        assertNull(next(video(1, 1, false), video(1, 2, false)))
        assertEquals("1:2", next(video(1, 1, true), video(1, 2, false)))
        // An episode left out earlier is not what comes next.
        assertEquals("2:1", next(video(1, 1, false), video(1, 2, true), video(2, 1, false)))
        // Not out yet, or only specials are left.
        assertNull(next(video(1, 1, true), video(1, 2, false, "2027-01-01T00:00:00Z"), video(0, 1, false)))
        assertEquals("1:2", next(video(1, 1, true), video(1, 2, false, released = null)))
        assertNull(next(video(1, 1, true)))
    }

    @Test
    fun whatIsNotOutYet() {
        fun video(title: String, released: String?) = Video("v", title, 4, 1, released, null, null, false, 0f)
        val old = video("Farewell", "2020-09-04T00:00:00Z")
        val soon = video("Farewell", "2099-01-01T00:00:00Z")
        val unknown = video("TBA", null)
        assertEquals(listOf(false, true, true), listOf(old, soon, unknown).map { it.notOutYet(listOf(old, soon, unknown), now) })
        // A real title without a date, and a series without any dates: nothing can be said.
        assertEquals(false, video("The Return", null).notOutYet(listOf(old), now))
        assertEquals(false, video("Episode 3", null).notOutYet(listOf(unknown), now))
    }

    /** The list says the same as each episode by itself. */
    @Test
    fun theDatesOfAWholeSeries() {
        fun video(id: String, title: String, released: String?) = Video(id, title, 4, 1, released, null, null, false, 0f)
        val videos = listOf(
            video("old", "Farewell", "2020-09-04T00:00:00Z"), video("yesterday", "x", "2026-12-22T03:00:00Z"), video("soon", "x", "2026-12-25T02:00:00Z"),
            video("unknown", "TBA", null), video("untold", "The Return", null), video("old", "TBA", null),
        )
        val dates = episodeDates(videos, now, utc)
        assertEquals(
            mapOf(
                "old" to EpisodeDate("Fri 4 Sep 2020", false), "yesterday" to EpisodeDate("yesterday", false), "soon" to EpisodeDate("Out Fri 25 Dec", true),
                "unknown" to EpisodeDate("Not out yet", true), "untold" to EpisodeDate(null, false),
            ),
            dates,
        )
        for (video in videos.dropLast(1)) assertEquals(video.notOutYet(videos, now), dates.getValue(video.id).notOut)
        assertEquals(EpisodeDate(null, false), episodeDates(videos.subList(3, 4), now, utc)["unknown"])
        // The device's day.
        assertEquals("Out tomorrow", episodeDates(videos, now, UtcOffset { -5 * 3600 })["soon"]?.day)
    }
}
