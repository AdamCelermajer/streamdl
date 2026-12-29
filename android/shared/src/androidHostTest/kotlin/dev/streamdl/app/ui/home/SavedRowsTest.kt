package dev.streamdl.app.ui.home

import dev.streamdl.app.PretendCore
import dev.streamdl.app.bridge.CatalogRow
import dev.streamdl.app.bridge.HomeRow
import dev.streamdl.app.bridge.User
import dev.streamdl.app.platform.monotonicMillis
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/** The rows of the last time, for the app's first pictures and for Home ([SavedRows]). */
class SavedRowsTest {
    private val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun start() {
        PretendCore.begin()
        runBlocking { SavedRows.forHome(PretendCore) }
        PretendCore.asked.clear()
    }

    private fun reads() = PretendCore.asked.count { it == "saved home" }

    @Test
    fun they_are_read_once_for_both() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        PretendCore.savedRows = {
            gate.await()
            listOf(HomeRow(0, CatalogRow("a", "A", "Addon", "movie", emptyList(), null)))
        }
        val pictures = async(Dispatchers.Default) { SavedRows.readAhead(app, PretendCore) }
        while (reads() == 0) delay(5)
        // Home comes while they are being read.
        val home = async(Dispatchers.Default) { SavedRows.forHome(PretendCore) }
        delay(50)
        gate.complete(Unit)
        assertSame(pictures.await(), home.await())
        assertEquals(1, reads())
    }

    @Test
    fun later_home_reads_them_anew() = runBlocking {
        SavedRows.readAhead(app, PretendCore)
        SavedRows.forHome(PretendCore)
        SavedRows.forHome(PretendCore)
        assertEquals(2, reads())
        SavedRows.readAhead(app, PretendCore)
        SavedRows.forHome(PretendCore, now = monotonicMillis() + 60_000)
        assertEquals(4, reads())
    }

    @Test
    fun nobody_gets_those_of_somebody_else() = runBlocking {
        PretendCore.signedIn = User("one", "one@example.com", null)
        SavedRows.readAhead(app, PretendCore)
        PretendCore.signedIn = User("two", "two@example.com", null)
        SavedRows.forHome(PretendCore)
        assertEquals(2, reads())
    }

    @Test
    fun a_reading_that_failed_is_done_again() = runBlocking {
        PretendCore.savedRows = { error("not now") }
        assertFailsWith<IllegalStateException> { SavedRows.readAhead(app, PretendCore) }
        PretendCore.savedRows = { emptyList() }
        assertEquals(emptyList(), SavedRows.forHome(PretendCore))
        assertEquals(2, reads())
    }
}
