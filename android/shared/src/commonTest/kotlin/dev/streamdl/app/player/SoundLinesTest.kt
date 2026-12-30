package dev.streamdl.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SoundLinesTest {
    @Test
    fun aLineSaysTheLanguageAndTheSpeakers() {
        val lines = soundLines(
            listOf(
                SoundTrack(0, "pl", "Polski - 5.1 DD+", 6, "E-AC3"), SoundTrack(1, "eng", "English", 8, "TrueHD"), SoundTrack(2, "en", "Commentary by the director", 2, "AAC"),
                SoundTrack(3, null, "Original", 0, null), SoundTrack(4, null, null, 1, "MP3"), SoundTrack(5, "fr", null, 6, "AC3"), SoundTrack(6, "fr", null, 6, "AC3"),
            ),
            chosen = 1,
        )
        assertEquals(listOf("Polski, 5.1", "English, 7.1", "English, stereo", "Original", "Track 5, mono", "Français, 5.1", "Français, 5.1"), lines.map { it.title })
        assertEquals(listOf(null, null, "Commentary by the director", null, null, "1 of 2", "2 of 2"), lines.map { it.detail })
        assertEquals(listOf(1), lines.filter { it.selected }.map { it.id })
        assertEquals("E-AC3", lines[0].format)
    }

    @Test
    fun whatVlcCallsThem() {
        fun letters(text: String) = text.foldIndexed(0) { place, all, c -> all or (c.code shl (8 * place)) }
        assertEquals(listOf("AC3", "E-AC3", "AAC", "DTS", "TrueHD", "Opus", "PCM"), listOf("a52 ", "eac3", "mp4a", "dts ", "trhd", "Opus", "s16l").map { soundFormat(letters(it)) })
        assertNull(soundFormat(0))
        assertEquals("English" to "SDH", trackOfName("SDH - [English]"))
        assertEquals("Romanian" to null, trackOfName("Track 2 - [Romanian]"))
        assertEquals(null to null, trackOfName("Track 3"))
        assertEquals(null to "Commentary", trackOfName("Commentary"))
    }
}
