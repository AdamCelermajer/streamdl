package dev.streamdl.app.desktop

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.core.FakeCore
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The sample profiles the screens are built with. */
class FakeProfilesTest {
    @Test
    fun `each sample profile has a library of its own`() = runBlocking {
        val core = FakeCore()
        assertTrue(core.profiles().isEmpty())
        core.login("a@example.org", "x")
        val (alex, kids, sam) = core.profiles()
        assertEquals(listOf("Alex", "Kids", "Sam"), listOf(alex.name, kids.name, sam.name))
        val libraries = mutableListOf(core.library())
        core.switchProfile(kids.id, null)
        libraries += core.library()
        assertTrue(core.addons().all { it.protected && it.configureUrl == null })
        assertFailsWith<CoreException.Unsupported> { core.installAddon("https://new.example/manifest.json") }
        assertFailsWith<CoreException.WrongPin> { core.switchProfile(sam.id, "4321") }
        assertEquals(kids.id, core.user()?.id)
        core.switchProfile(sam.id, "1234")
        libraries += core.library()
        assertEquals(3, libraries.map { list -> list.map { it.id }.toSet() }.toSet().size)
    }

    @Test
    fun `a start with a PIN`() = runBlocking {
        val core = FakeCore()
        core.startWithPin()
        val sam = core.pinNeeded()!!
        core.switchProfile(sam.id, "1234")
        assertNull(core.pinNeeded())
    }
}
