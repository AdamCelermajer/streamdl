package dev.streamdl.app.desktop.player.linux

import dev.streamdl.app.desktop.player.linux.Caution.Companion.WAYS
import dev.streamdl.app.desktop.player.linux.Caution.Doing
import dev.streamdl.app.platform.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CautionTest {
    private val notes = object : KeyValueStore {
        val values = HashMap<String, String>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
        override fun getBoolean(key: String, default: Boolean) = values[key]?.toBoolean() ?: default
        override fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
    }
    private var today = 1000L
    private fun start() = Caution(notes) { today }

    @Test
    fun aFilmThatWentWellChangesNothing() {
        start().run {
            begins(Doing.FILM)
            wentWell()
        }
        start().run {
            assertEquals(WAYS[0], way)
            assertTrue(hdr)
        }
    }

    @Test
    fun eachFallIsFollowedByAMoreCarefulWay() {
        start().begins(Doing.FILM)
        assertEquals("no", start().way["hwdec"])
        // Only the next start after a fall is told, and it stays with that way.
        assertEquals(WAYS[1], start().way)
        assertFalse(start().hdr)
        for (level in listOf(2, 3, 3)) {
            start().begins(Doing.FILM)
            assertEquals(WAYS[level], start().way)
        }
        assertEquals("x11", WAYS.last()["vo"])
    }

    @Test
    fun aFallInTheWindowForHdrOnlyTakesThatAway() {
        start().begins(Doing.HDR)
        start().run {
            assertEquals(WAYS[0], way)
            assertFalse(hdr)
        }
    }

    @Test
    fun afterAWeekTheGoodWayIsTriedAgain() {
        start().begins(Doing.FILM)
        start().withoutHdr()
        today += 6
        assertEquals(WAYS[1], start().way)
        today += 1
        assertEquals(WAYS[0], start().way)
        assertTrue(start().hdr)
    }

    @Test
    fun strangeNotesDoNoHarm() {
        notes.values += mapOf("careful" to "x", "no_hdr" to "?", "doing" to "ELSE")
        assertEquals(WAYS[0], start().way)
        notes.values["careful"] = "99 1000"
        assertEquals(WAYS.last(), start().way)
    }
}
