package dev.streamdl.app.ui.tv

import kotlin.test.Test
import kotlin.test.assertEquals

class TitleCardTest {
    @Test
    fun a_running_time_is_said_in_hours() {
        assertEquals("3 h 1 min", hours("181 min"))
        assertEquals("2 h", hours("120 min"))
        assertEquals("57 min", hours("57 min"))
        assertEquals("1 h 27 min", hours("87min"))
        assertEquals("Drama", hours("Drama"))
        assertEquals("2011–2019", hours("2011–2019"))
    }
}
