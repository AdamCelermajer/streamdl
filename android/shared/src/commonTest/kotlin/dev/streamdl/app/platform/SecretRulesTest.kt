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

    /** The key file; [locked]: it is there, and cannot be read. */
    private class FakeFile(var bytes: ByteArray? = null) : SpareKey {
        var locked = false
        var full = false
        override fun read(): SecretRead = if (locked) SecretRead.Failed(1) else bytes?.let { SecretRead.Found(it.copyOf()) } ?: SecretRead.NotFound
        override fun write(key: ByteArray): Boolean {
            if (!full) bytes = key.copyOf()
            return !full
        }
    }

    private val errSecInteractionNotAllowed = -25308
    private fun key(b: Int) = ByteArray(32) { b.toByte() }

    /** One start of the app. */
    private fun start(store: SecretStore, file: SpareKey = FakeFile(), sealed: Boolean = false, newKey: () -> ByteArray? = { error("no new key") }) =
        SecretRules.storageKey(store, "storage_key", file, { sealed }, newKey)

    @Test
    fun aNewKeyIsMadeOnlyWhenThereIsNone() {
        val store = FakeStore()
        val file = FakeFile()
        assertContentEquals(key(7), start(store, file) { key(7) })
        assertContentEquals(key(7), store.items["storage_key"])
        assertNull(file.bytes, "the Keychain has it: it is in no file")
        // The next run reads the same key and makes no new one.
        assertContentEquals(key(7), start(store, file, sealed = true))
    }

    @Test
    fun aLockedKeychainNeverReplacesTheKey() {
        for (sealed in listOf(true, false)) {
            val store = FakeStore()
            val file = FakeFile()
            store.items["storage_key"] = key(1)
            store.readStatus = errSecInteractionNotAllowed // the phone was not unlocked since it started
            assertNull(start(store, file, sealed))
            assertEquals(listOf("read"), store.calls, "nothing is written or deleted")
            assertContentEquals(key(1), store.items["storage_key"])
            assertNull(file.bytes)
        }
    }

    @Test
    fun aStoredItemThatIsNotAKeyIsLeftAlone() {
        val store = FakeStore()
        store.items["storage_key"] = ByteArray(5)
        assertNull(start(store))
        assertEquals(5, store.items["storage_key"]?.size)
    }

    @Test
    fun anAppWithoutAKeychainKeepsItsKeyInAFile() {
        val store = FakeStore()
        val file = FakeFile()
        store.readStatus = SecretRules.NO_RIGHT
        store.addStatus = SecretRules.NO_RIGHT
        assertContentEquals(key(2), start(store, file) { key(2) })
        // Every later start has the same key, also one that could use the Keychain.
        assertContentEquals(key(2), start(store, file, sealed = true))
        store.readStatus = null
        store.items["storage_key"] = key(9)
        assertContentEquals(key(2), start(store, file, sealed = true), "what is on the disk was sealed with the one in the file")
    }

    @Test
    fun anAppThatLostTheRightToTheKeychainStartsAnew() {
        val store = FakeStore()
        val file = FakeFile()
        store.readStatus = SecretRules.NO_RIGHT
        assertContentEquals(key(3), start(store, file, sealed = true) { key(3) }, "the old key is never coming back")
        assertContentEquals(key(3), start(store, file, sealed = true))
    }

    @Test
    fun aKeychainThatTakesNoKeyOrForgetsItIsNotReliedOn() {
        val refuses = FakeStore().apply { addStatus = SecretRules.NO_RIGHT }
        val file = FakeFile()
        assertContentEquals(key(4), start(refuses, file) { key(4) })
        assertContentEquals(key(4), file.bytes)
        // It took the key of the last run, and has none now.
        val forgets = FakeStore()
        val other = FakeFile()
        assertContentEquals(key(5), start(forgets, other, sealed = true) { key(5) })
        assertContentEquals(key(5), other.bytes)
        assertEquals(listOf("read"), forgets.calls)
    }

    @Test
    fun aKeychainThatIsOutOfOrderKeepsWhatWasSealed() {
        val store = FakeStore()
        val file = FakeFile()
        store.readStatus = -25291 // errSecNotAvailable
        assertNull(start(store, file, sealed = true))
        assertNull(file.bytes)
        assertContentEquals(key(6), start(store, file) { key(6) }, "nothing can be lost yet")
        assertContentEquals(key(6), file.bytes)
    }

    @Test
    fun aKeyThatCannotBeStoredIsNotUsed() {
        val store = FakeStore()
        store.addStatus = SecretRules.NO_RIGHT
        assertNull(start(store, FakeFile().apply { full = true }) { key(2) })
        assertNull(start(FakeStore()) { null })
    }

    @Test
    fun withoutAFileItIsTheKeychainOrNothing() {
        fun start(store: SecretStore, newKey: () -> ByteArray? = { error("no new key") }) = SecretRules.storageKey(store, "storage_key", newKey = newKey)
        val store = FakeStore()
        assertContentEquals(key(1), start(store) { key(1) })
        assertContentEquals(key(1), start(store))
        for (status in listOf(SecretRules.NO_RIGHT, SecretRules.LOCKED, -25291)) {
            store.readStatus = status
            assertNull(start(store))
        }
        assertContentEquals(key(1), store.items["storage_key"])
        assertNull(start(FakeStore().apply { addStatus = -25291 }) { key(2) })
    }

    @Test
    fun aFileThatCannotBeReadNowIsNotReplaced() {
        val store = FakeStore()
        val file = FakeFile(key(8)).apply { locked = true }
        assertNull(start(store, file, sealed = true))
        assertEquals(emptyList<String>(), store.calls)
        file.locked = false
        assertContentEquals(key(8), start(store, file, sealed = true))
        // A broken one opens nothing, and gives way.
        val broken = FakeFile(ByteArray(3))
        assertContentEquals(key(9), start(FakeStore().apply { readStatus = SecretRules.NO_RIGHT }, broken) { key(9) })
        assertContentEquals(key(9), broken.bytes)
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
