package dev.streamdl.app.platform

/**
 * The rules of the iOS Keychain items (docs/IOS_DESIGN.md 5.2), apart from the Security calls so
 * that they can be tested anywhere ([SecretStore] is the Keychain on iOS, a map in the tests).
 *
 * The storage key seals the app's secrets on disk: losing it loses them. So a read that fails
 * for any reason other than "there is no such item" (the phone is still locked after a restart,
 * `errSecInteractionNotAllowed`; the Keychain is busy) never leads to a new key or to a write:
 * the run goes on without the key, and the item stays as it is for the next run.
 */
object SecretRules {
    /** `errSecSuccess`. */
    const val OK = 0

    /** `errSecItemNotFound`. */
    const val NOT_FOUND = -25300

    /** `errSecDuplicateItem`. */
    const val DUPLICATE = -25299

    const val STORAGE_KEY_SIZE = 32

    /**
     * The storage key: the stored one; a new one ([newKey], random bytes) only when there is no
     * item at all. Null when the Keychain cannot be read now, the stored item is not a key, or
     * a new key could not be stored and read back.
     */
    fun storageKey(store: SecretStore, account: String, newKey: () -> ByteArray?): ByteArray? =
        when (val read = store.read(account)) {
            is SecretRead.Found -> read.bytes.takeIf { it.size == STORAGE_KEY_SIZE }
            is SecretRead.Failed -> null
            SecretRead.NotFound -> {
                val key = newKey()?.takeIf { it.size == STORAGE_KEY_SIZE }
                if (key == null || !write(store, account, key)) {
                    null
                } else {
                    (store.read(account) as? SecretRead.Found)?.bytes?.takeIf { it.contentEquals(key) }
                }
            }
        }

    /**
     * Stores [value] under [account], or removes the item (null). An existing item is updated in
     * place, so that a failed write never leaves the account without its old value; an item is
     * added only when there is none.
     */
    fun write(store: SecretStore, account: String, value: ByteArray?): Boolean {
        if (value == null) {
            val status = store.delete(account)
            return status == OK || status == NOT_FOUND
        }
        when (store.update(account, value)) {
            OK -> return true
            NOT_FOUND -> {}
            else -> return false
        }
        return when (store.add(account, value)) {
            OK -> true
            // Added by someone else in between: update that one.
            DUPLICATE -> store.update(account, value) == OK
            else -> false
        }
    }
}

/** A Keychain read. */
sealed interface SecretRead {
    class Found(val bytes: ByteArray) : SecretRead
    data object NotFound : SecretRead
    /** Any other OSStatus: not known now, the item may well be there. */
    class Failed(val status: Int) : SecretRead
}

/** The Keychain calls [SecretRules] needs; each returns the OSStatus. */
interface SecretStore {
    fun read(account: String): SecretRead
    fun update(account: String, value: ByteArray): Int
    fun add(account: String, value: ByteArray): Int
    fun delete(account: String): Int
}

/**
 * Where a background download's file goes, kept between launches as a path relative to the
 * downloads folder: an app update or a new signature moves the app's container, so an absolute
 * path from the last launch can point to a folder that is gone.
 */
object StagingPaths {
    /** What is stored for [path]: relative to [root] when it is inside it, else [path] as is. */
    fun toStored(root: String, path: String): String {
        val base = root.trimEnd('/') + "/"
        return if (path.startsWith(base) && path.length > base.length) path.removePrefix(base) else path
    }

    /** The absolute path for a stored one, under the current [root]. */
    fun fromStored(root: String, stored: String): String =
        if (stored.startsWith("/")) stored else root.trimEnd('/') + "/" + stored
}
