package dev.streamdl.app

import dev.streamdl.app.player.PlayerPlace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the player does when its small window opens and closes, and when the app is left. */
class PlayerPlaceTest {
    private val did = ArrayList<String>()
    private var whenShown: (() -> Unit)? = null
    private val place = PlayerPlace(object : PlayerPlace.Act {
        override fun hideScreen() { did += "hide" }
        override fun showScreen(done: () -> Unit) {
            did += "show"
            whenShown = done
        }
        override fun pause() { did += "pause" }
        override fun makeFull() { did += "full" }
        override fun seenAgain() { did += "seen" }
        override fun close() { did += "close" }
    })

    private fun did(vararg what: String) {
        assertEquals(what.toList(), did)
        did.clear()
    }

    @Test
    fun theButtonFreesTheAppAndTheWindowBringsThePlayerBack() {
        place.opened(asked = true, active = true)
        did("hide")
        assertTrue(place.small)
        assertFalse(place.hasScreen)
        var there = false
        place.back { there = true }
        did("show")
        // The window waits for the screen.
        assertFalse(there)
        whenShown?.invoke()
        assertTrue(there)
        place.closed(back = true)
        did()
        assertTrue(place.hasScreen)
        assertFalse(place.small)
    }

    @Test
    fun closingTheWindowWithoutAPlayerBehindItClosesTheFilm() {
        place.opened(asked = true, active = true)
        did("hide")
        place.closed(back = false)
        did("close")
    }

    @Test
    fun leavingTheAppKeepsThePlayerAndComingBackOpensItAgain() {
        // iOS opens the window while the app is being left, before it says that it was.
        place.opened(asked = false, active = false)
        place.left(small = true)
        did()
        assertTrue(place.hasScreen)
        place.returns()
        did()
        place.returned()
        did("full")
        place.back { did += "there" }
        did("there")
        place.closed(back = true)
        did()
    }

    @Test
    fun comingBackBeforeTheWindowWasOpen() {
        place.returned()
        did()
        place.opened(asked = false, active = true)
        did("full")
    }

    @Test
    fun theFilmStopsWhereNobodySeesIt() {
        place.left(small = false)
        did("pause")
        place.returns()
        place.returned()
        did("seen")
        // The window is closed while the app is away: the player waits there, paused.
        place.opened(asked = false, active = false)
        place.left(small = true)
        place.closed(back = false)
        did("pause")
        place.returns()
        place.returned()
        did("seen")
        // The phone is locked.
        place.opened(asked = false, active = false)
        place.left(small = true)
        place.hidden(true)
        place.hidden(false)
        did("pause", "seen")
    }

    @Test
    fun aWindowThatDoesNotOpen() {
        place.closed(back = false)
        did()
        // The film went on, for the window that was to come.
        place.left(small = true)
        place.closed(back = false)
        did("pause")
    }

    @Test
    fun aQuestionBringsThePlayerBackOnceAndOnlyIntoAnAppThatIsUsed() {
        place.needsScreen()
        did()
        place.opened(asked = true, active = true)
        did("hide")
        place.left(small = true)
        place.needsScreen()
        did()
        place.returns()
        place.returned()
        did()
        place.needsScreen()
        place.needsScreen()
        did("full")
    }
}
