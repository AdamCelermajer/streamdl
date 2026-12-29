package dev.streamdl.app.desktop

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.ProfileDraft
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

    @Test
    fun `a sample profile is made, changed and deleted`() = runBlocking<Unit> {
        val core = FakeCore()
        core.login("a@example.org", "x")
        core.saveProfile(null, ProfileDraft("Mia", 3, "2468", managesAddons = false, copyAddons = true))
        val mia = core.profiles().last()
        assertEquals(listOf("Mia", 3, true, false), listOf(mia.name, mia.avatar, mia.needsPin, mia.managesAddons))
        core.saveProfile(mia.id, ProfileDraft("Mila", null, "", managesAddons = true, copyAddons = false))
        val mila = core.profiles().last()
        assertEquals(listOf("Mila", 3, false, true), listOf(mila.name, mila.avatar, mila.needsPin, mila.managesAddons))
        core.deleteProfile(mia.id)
        assertEquals(3, core.profiles().size)
        core.switchProfile(core.profiles()[1].id, null)
        assertFailsWith<CoreException.Unsupported> { core.deleteProfile(mia.id) }
    }
}
