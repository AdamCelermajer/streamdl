package dev.streamdl.app.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Keychain rules of the iOS app ([SecretRules]) over a fake Keychain, and [StagingPaths]. */
class SecretRulesTest {
    /** A Keychain in memory; [readStatus] / [updateStatus] / [addStatus] force an OSStatus. */
    private class FakeStore : SecretStore {
        val items = HashMap<String, ByteArray>()
        var readStatus: Int? = null
        var updateStatus: Int? = null
        var addStatus: Int? = null
        val calls = ArrayList<String>()

        override fun read(account: String): SecretRead {
            calls += "read"
            readStatus?.let { return SecretRead.Failed(it) }
            return items[account]?.let { SecretRead.Found(it.copyOf()) } ?: SecretRead.NotFound
        }

        override fun update(account: String, value: ByteArray): Int {
            calls += "update"
            updateStatus?.let { return it }
            if (account !in items) return SecretRules.NOT_FOUND
            items[account] = value.copyOf()
            return SecretRules.OK
        }

        override fun add(account: String, value: ByteArray): Int {
            calls += "add"
            addStatus?.let { return it }
            if (account in items) return SecretRules.DUPLICATE
            items[account] = value.copyOf()
            return SecretRules.OK
        }

        override fun delete(account: String): Int {
            calls += "delete"
            return if (items.remove(account) != null) SecretRules.OK else SecretRules.NOT_FOUND
        }
    }

    private val errSecInteractionNotAllowed = -25308
    private fun key(b: Int) = ByteArray(32) { b.toByte() }

    @Test
    fun aNewKeyIsMadeOnlyWhenThereIsNone() {
        val store = FakeStore()
        val made = SecretRules.storageKey(store, "storage_key") { key(7) }
        assertContentEquals(key(7), made)
        assertContentEquals(key(7), store.items["storage_key"])
        // The next run reads the same key and makes no new one.
        val again = SecretRules.storageKey(store, "storage_key") { error("no new key when there is one") }
        assertContentEquals(key(7), again)
    }

    @Test
    fun aLockedKeychainNeverReplacesTheKey() {
        val store = FakeStore()
        store.items["storage_key"] = key(1)
        store.readStatus = errSecInteractionNotAllowed // the phone was not unlocked since it started
        val got = SecretRules.storageKey(store, "storage_key") { error("no new key on a failed read") }
        assertNull(got)
        assertEquals(listOf("read"), store.calls, "nothing is written or deleted")
        assertContentEquals(key(1), store.items["storage_key"])
    }

    @Test
    fun aStoredItemThatIsNotAKeyIsLeftAlone() {
        val store = FakeStore()
        store.items["storage_key"] = ByteArray(5)
        assertNull(SecretRules.storageKey(store, "storage_key") { error("not replaced") })
        assertEquals(5, store.items["storage_key"]?.size)
    }

    @Test
    fun aKeyThatCannotBeStoredIsNotUsed() {
        val store = FakeStore()
        store.addStatus = -34018 // errSecMissingEntitlement
        assertNull(SecretRules.storageKey(store, "storage_key") { key(2) })
        assertNull(SecretRules.storageKey(FakeStore(), "storage_key") { null })
    }

    @Test
    fun writesUpdateInPlaceAndAddOnlyWhenMissing() {
        val store = FakeStore()
        assertTrue(SecretRules.write(store, "a_secret", "a".encodeToByteArray()))
        assertEquals(listOf("update", "add"), store.calls)
        store.calls.clear()
        assertTrue(SecretRules.write(store, "a_secret", "b".encodeToByteArray()))
        assertEquals(listOf("update"), store.calls, "an existing item is updated, never deleted first")
        assertEquals("b", store.items["a_secret"]?.decodeToString())
    }

    @Test
    fun aFailedUpdateKeepsTheOldValue() {
        val store = FakeStore()
        store.items["a_secret"] = "old".encodeToByteArray()
        store.updateStatus = errSecInteractionNotAllowed
        assertFalse(SecretRules.write(store, "a_secret", "new".encodeToByteArray()))
        assertEquals(listOf("update"), store.calls, "no delete, no add after a failed update")
        assertEquals("old", store.items["a_secret"]?.decodeToString())
    }

    @Test
    fun anItemAddedInBetweenIsUpdated() {
        val store = FakeStore()
        store.addStatus = SecretRules.DUPLICATE
        var updates = 0
        val racing = object : SecretStore by store {
            override fun update(account: String, value: ByteArray): Int =
                if (updates++ == 0) SecretRules.NOT_FOUND else SecretRules.OK
        }
        assertTrue(SecretRules.write(racing, "a_secret", "v".encodeToByteArray()))
        assertEquals(2, updates)
    }

    @Test
    fun removingIsFineWhenThereIsNothing() {
        val store = FakeStore()
        assertTrue(SecretRules.write(store, "a_secret", null))
        store.items["a_secret"] = "x".encodeToByteArray()
        assertTrue(SecretRules.write(store, "a_secret", null))
        assertFalse("a_secret" in store.items)
    }

    @Test
    fun stagingPathsAreKeptRelativeToTheDownloadsFolder() {
        val old = "/var/mobile/Containers/Data/Application/AAAA/Documents"
        val new = "/var/mobile/Containers/Data/Application/BBBB/Documents"
        val stored = StagingPaths.toStored(old, "$old/.staging/d1/Movie (2001).mkv")
        assertEquals(".staging/d1/Movie (2001).mkv", stored)
        // After an update the container moved: the same entry points into the new one.
        assertEquals("$new/.staging/d1/Movie (2001).mkv", StagingPaths.fromStored(new, stored))
        assertEquals("$new/x", StagingPaths.fromStored("$new/", "x"))
        // A path outside the folder (or one stored by 0.2.0) stays absolute.
        assertEquals("/tmp/other.mkv", StagingPaths.toStored(old, "/tmp/other.mkv"))
        assertEquals("/tmp/other.mkv", StagingPaths.fromStored(new, "/tmp/other.mkv"))
        // Only whole folder names count: ".../Documents2/x" is not inside ".../Documents".
        assertEquals("${old}2/x", StagingPaths.toStored(old, "${old}2/x"))
    }
}
