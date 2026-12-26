package dev.streamdl.app.desktop.mac

import dev.streamdl.app.desktop.Os
import dev.streamdl.app.platform.SecretRead
import dev.streamdl.app.platform.SecretRules
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The real login keychain, so only on a Mac; its item goes away again. */
class KeychainTest {
    private val service = "io.github.adamcelermajer.streamdl.test"
    private val keychain = if (Os.current == Os.MAC) Keychain(service) else null

    @AfterTest
    fun clean() {
        keychain?.delete("storage_key")
    }

    @Test
    fun theStorageKeyIsMadeOnceAndStays() {
        val first = assertNotNull((keychain ?: return).storageKey())
        assertEquals(SecretRules.STORAGE_KEY_SIZE, first.size)
        assertContentEquals(first, Keychain(service).storageKey())
    }

    @Test
    fun whatIsNoKeyIsNotReplaced() {
        val keychain = keychain ?: return
        assertIs<SecretRead.NotFound>(keychain.read("storage_key"))
        assertEquals(SecretRules.OK, keychain.add("storage_key", byteArrayOf(1, 2, 3)))
        assertEquals(SecretRules.DUPLICATE, keychain.add("storage_key", ByteArray(32)))
        assertNull(keychain.storageKey())
        assertContentEquals(byteArrayOf(1, 2, 3), assertIs<SecretRead.Found>(keychain.read("storage_key")).bytes)
        assertEquals(SecretRules.OK, keychain.update("storage_key", ByteArray(32) { 7 }))
        assertContentEquals(ByteArray(32) { 7 }, keychain.storageKey())
        assertEquals(SecretRules.OK, keychain.delete("storage_key"))
    }
}
