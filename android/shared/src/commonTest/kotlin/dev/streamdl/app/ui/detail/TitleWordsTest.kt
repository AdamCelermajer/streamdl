package dev.streamdl.app.ui.detail

import dev.streamdl.app.ui.episodes.UtcOffset
import dev.streamdl.app.ui.episodes.longDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class TitleWordsTest {
    @Test
    fun saysHowLongATitleIs() {
        assertEquals("1\u00A0h 53\u00A0min", lengthText("113 min"))
        assertEquals("1\u00A0h 53\u00A0min", lengthText("1h 53min"))
        assertEquals("2\u00A0h", lengthText("120 min"))
        assertEquals("12\u00A0min", lengthText("12 min"))
        assertEquals("feature", lengthText("feature"))
        assertNull(lengthText(" "))
        assertNull(lengthText(null))
    }

    @Test
    fun saysTheYearsOfASeries() {
        assertEquals("2006 to 2022", yearsText("2006-2022"))
        assertEquals("2006 to 2022", yearsText("2006–2022"))
        assertEquals("Since 2019", yearsText("2019-"))
        assertEquals("2019", yearsText("2019–2019"))
        assertEquals("1963", yearsText("1963"))
        assertNull(yearsText(""))
    }

    @Test
    fun numbersAnEpisodeOnce() {
        assertEquals("3. Sintel", episodeName(3, "Sintel"))
        assertEquals("Episode 3", episodeName(3, "Episode 3"))
        assertEquals("Episode 3", episodeName(3, ""))
        assertEquals("Sintel", episodeName(null, "Sintel"))
    }

    @Test
    fun saysADateInFull() {
        assertEquals("26 September 2012", longDate(Instant.parse("2012-09-26T00:00:00Z"), UtcOffset { 0 }))
        assertEquals("1 March 2024", longDate(Instant.parse("2024-02-29T23:30:00Z"), UtcOffset { 3600 }))
    }
}
