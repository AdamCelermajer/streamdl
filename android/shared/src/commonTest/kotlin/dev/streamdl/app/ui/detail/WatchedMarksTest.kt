package dev.streamdl.app.ui.detail

import dev.streamdl.app.bridge.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class WatchedMarksTest {
    private val now = Instant.parse("2026-12-23T12:00:00Z")

    private fun video(season: Int?, n: Int, watched: Boolean = false, released: String = "2020-01-01T00:00:00Z") =
        Video(id = "$season:$n", title = "", season = season, episode = n, released = released, overview = null, thumbnail = null, watched = watched, progress = 0f)

    private fun choices(videos: List<Video>, id: String) =
        markChoices(videos, videos.single { it.id == id }, now).map { "${it.label}: ${it.videos.joinToString(" ") { v -> v.id }}" }

    @Test
    fun anEpisodeAllUpToItOrItsSeason() {
        // Specials come last in a title's list. 2:3 is not out yet.
        val videos = listOf(video(1, 1, true), video(1, 2), video(2, 1), video(2, 2), video(2, 3, released = "2027-01-01T00:00:00Z"), video(0, 1), video(0, 2))
        assertEquals(
            listOf("Mark as watched: 2:1", "Mark all up to here: 1:2 2:1", "Mark season 2 as watched: 2:1 2:2"),
            choices(videos, "2:1"),
        )
        // "Up to here" is the rest of season 1: said once.
        assertEquals(listOf("Mark as watched: 1:2"), choices(videos, "1:2"))
        assertEquals(listOf("Mark as not watched: 1:1", "Mark season 1 as watched: 1:2"), choices(videos, "1:1"))
        // Nothing comes before a special.
        assertEquals(listOf("Mark as watched: 0:2", "Mark the specials as watched: 0:1 0:2"), choices(videos, "0:2"))
    }

    @Test
    fun aWatchedSeasonCanBeTakenBack() {
        val videos = listOf(video(1, 1, true), video(1, 2, true), video(1, 3, released = "2027-01-01T00:00:00Z"))
        assertEquals(listOf("Mark as not watched: 1:2", "Mark season 1 as not watched: 1:1 1:2"), choices(videos, "1:2"))
    }

    @Test
    fun withoutSeasons() {
        val videos = listOf(video(null, 1), video(null, 2))
        assertEquals(listOf("Mark as watched: null:2", "Mark all up to here: null:1 null:2"), choices(videos, "null:2"))
        assertEquals(listOf("Mark as watched: null:1"), choices(videos, "null:1"))
    }

    /** One menu for all rows: it belongs to the row it was asked at last. */
    @Test
    fun theMenuOfTheList() {
        val videos = listOf(video(1, 1), video(1, 2), video(1, 3, true))
        val marked = ArrayList<String>()
        val menu = MarkMenu({ videos }) { list, watched -> marked += list.joinToString(" ") { it.id } + " $watched" }
        // Nothing before it: marked at once.
        menu.tap(videos[0])
        assertEquals(listOf("1:1 true"), marked)
        assertEquals(null, menu.videoId)
        // One before it is not watched: asked.
        menu.tap(videos[1])
        assertEquals("1:2" to true, menu.videoId to menu.open)
        menu.choose(menu.choices[1])
        assertEquals(listOf("1:1 true", "1:1 1:2 true"), marked)
        assertEquals(false, menu.open)
        // Its lines are still there while it closes.
        assertEquals(2, menu.choices.size)
        menu.ask(videos[2])
        // The row before goes away: that is not the one with the menu.
        menu.gone("1:2")
        assertEquals("1:3" to true, menu.videoId to menu.open)
        menu.gone("1:3")
        assertEquals(false, menu.open)
    }
}
