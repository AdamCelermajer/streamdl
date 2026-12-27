package dev.streamdl.app.desktop.player

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharpSubtitlesTest {
    private fun track(id: Int, codec: String, language: String? = "eng", forced: Boolean = false, hearing: Boolean = false) =
        MpvTrack(id, "sub", null, language, selected = false, file = null, codec, null, 0, 0, 0.0, still = false, forced, hearing)

    @Test
    fun textOfTheSameLanguageTakesThePlaceOfPictures() {
        val pictures = track(1, "hdmv_pgs_subtitle")
        val all = listOf(pictures, track(2, "subrip", "fre"), track(3, "subrip", forced = true), track(4, "ass", hearing = true), track(5, "subrip"))
        assertEquals(5, textInstead(pictures, all)?.id)
        assertEquals(4, textInstead(pictures, all.dropLast(1))?.id)
        assertNull(textInstead(pictures, all.take(3)))
        assertNull(textInstead(track(5, "subrip"), all))
    }

    @Test
    fun readsWhenLinesBegin() {
        assertContentEquals(longArrayOf(1_500, 3_723_004), SameTimes.startsOf("1\r\n00:00:01,500 --> 00:00:03,000\r\nAt 10:20, then\r\n\r\n2\r\n01:02:03,004 --> 01:02:05,000\r\nB\r\n"))
        assertContentEquals(longArrayOf(1_500, 61_000), SameTimes.startsOf("WEBVTT\n\n00:01.500 --> 00:03.000\nA\n\n01:01.000 --> 01:02.000 line:0\nB\n"))
        assertContentEquals(longArrayOf(5_250), SameTimes.startsOf("[Events]\nFormat: Layer, Start, End\nDialogue: 0,0:00:05.25,0:00:07.00,Default,,0,0,0,,Hello\n"))
    }

    @Test
    fun aFileFitsWhenItsLinesBeginWithTheVideos() {
        val starts = longArrayOf(1000, 5000, 9000, 12_000, 20_000, 26_000)
        val fits = SameTimes(starts)
        assertNull(fits.line(1100))
        // (The same line, seen again.)
        repeat(5) { assertNull(fits.line(1100)) }
        assertNull(fits.line(4900))
        // One that is not in it says nothing yet.
        assertNull(fits.line(7000))
        assertNull(fits.line(9150))
        assertEquals(true, fits.line(12_050))
    }

    @Test
    fun oneForAnotherVersionDoesNot() {
        val late = SameTimes(longArrayOf(2000, 6000, 10_000))
        assertNull(late.line(1000))
        assertEquals(false, late.line(5000))
        assertEquals(false, SameTimes(longArrayOf()).run { line(1); line(2) })
    }
}
