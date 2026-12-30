package dev.streamdl.app.desktop.player

import dev.streamdl.app.player.PlayRequest
import dev.streamdl.app.player.delayText
import kotlin.test.Test
import kotlin.test.assertEquals

class BarTextTest {
    private fun request(title: String, subtitle: String?, season: Int? = null, episode: Int? = null) =
        PlayRequest(url = "", title = title, subtitle = subtitle, kind = "series", metaId = "a", videoId = "b", season = season, episode = episode)

    @Test
    fun whatPlays() {
        assertEquals("Charade" to "1963", playing(request("Charade", "1963")))
        assertEquals("Charade" to null, playing(request("Charade", null)))
        assertEquals("Big Buck Bunny" to "Blender Shorts, episode 2", playing(request("Blender Shorts", "S01E02 - Big Buck Bunny", 1, 2)))
        assertEquals("One - Two" to "Show, season 3, episode 2", playing(request("Show", "S03E02 - One - Two", 3, 2)))
        assertEquals("Show" to "Episode 4", playing(request("Show", "S01E04 - ", 1, 4)))
    }

    private fun sound(id: Int, language: String?, title: String?, codec: String, channels: Int) = MpvTrack(id, "audio", title, language, false, null, codec, channels, 0, 0, 0.0, still = false)

    @Test
    fun soundTracks() {
        val tracks = listOf(
            sound(1, "eng", "English DTS-HD MA 5.1", "dts", 6), sound(2, "eng", null, "ac3", 6), sound(3, "eng", "Commentary", "aac", 2), sound(4, "pt-BR", "Stereo", "aac", 2), sound(5, null, "Original", "aac", 1),
            sound(6, "fre", null, "aac", 2), sound(7, "fre", null, "aac", 2), sound(8, null, null, "opus", 8),
        )
        assertEquals(
            listOf(
                "English" to "Surround 5.1, DTS", "English" to "Surround 5.1, Dolby Digital", "English" to "Commentary, Stereo", "Portuguese, Brazil" to "Stereo", "Original" to "Mono",
                "French" to "Stereo, 1", "French" to "Stereo, 2", "Track 8" to "Surround 7.1",
            ),
            soundNames(tracks),
        )
    }

    @Test
    fun speeds() = assertEquals(listOf("0.5", "1", "1.25", "2"), listOf(0.5f, 1f, 1.25f, 2f).map(::speedText))

    @Test
    fun delays() = assertEquals(listOf("0.0 s", "0.1 s", "-0.3 s", "-1.5 s", "12.0 s"), listOf(0, 100, -300, -1500, 12_000).map(::delayText))
}
