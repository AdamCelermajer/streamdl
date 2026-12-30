package dev.streamdl.app.platform

/**
 * The rules of the iOS Keychain items (docs/IOS_DESIGN.md 5.2), apart from the Security calls so
 * that they can be tested anywhere ([SecretStore] is the Keychain on iOS, a map in the tests).
 *
 * The storage key seals the app's secrets on disk: losing it loses them. So a read that fails
 * for the moment (the phone is still locked after a restart, `errSecInteractionNotAllowed`; the
 * Keychain is busy) never leads to a new key or to a write: the run goes on without the key, and
 * the item stays as it is for the next run.
 *
 * An app that was signed without the right to a Keychain never gets one, however often it starts.
 * Its key is kept in a file of its own ([SpareKey]): else the login would end with the app.
 */
object SecretRules {
    /** `errSecSuccess`. */
    const val OK = 0

    /** `errSecItemNotFound`. */
    const val NOT_FOUND = -25300

    /** `errSecDuplicateItem`. */
    const val DUPLICATE = -25299

    /** `errSecMissingEntitlement`: the app was signed without the right to a Keychain. */
    const val NO_RIGHT = -34018

    /** `errSecInteractionNotAllowed`: the phone was not unlocked yet since it started. */
    const val LOCKED = -25308

    const val STORAGE_KEY_SIZE = 32

    /**
     * The storage key: the one in [spare] if there is one, else the Keychain's, else a new one ([newKey],
     * random bytes). [sealedBefore]: something on the disk was sealed with a key of an earlier run.
     *
     * A new key goes into the Keychain. It goes into [spare] when the Keychain does not take it, or
     * has lost the one of before. Without a [spare] it is the Keychain or nothing. Null: there is a
     * key that cannot be read now, or no place takes one.
     */
    fun storageKey(store: SecretStore, account: String, spare: SpareKey? = null, sealedBefore: () -> Boolean = { false }, newKey: () -> ByteArray?): ByteArray? {
        when (val kept = spare?.read()) {
            // (Of another size it opens nothing: it is written anew.)
            is SecretRead.Found -> if (kept.bytes.size == STORAGE_KEY_SIZE) return kept.bytes
            is SecretRead.Failed -> return null
            SecretRead.NotFound, null -> {}
        }
        val inKeychain = when (val read = store.read(account)) {
            is SecretRead.Found -> return read.bytes.takeIf { it.size == STORAGE_KEY_SIZE }
            is SecretRead.Failed -> when {
                spare == null -> return null
                read.status == NO_RIGHT -> false
                read.status == LOCKED || sealedBefore() -> return null
                else -> false
            }
            SecretRead.NotFound -> !sealedBefore()
        }
        val key = newKey()?.takeIf { it.size == STORAGE_KEY_SIZE } ?: return null
        if (inKeychain && write(store, account, key) && (store.read(account) as? SecretRead.Found)?.bytes.contentEquals(key)) return key
        return key.takeIf { spare != null && spare.write(it) && (spare.read() as? SecretRead.Found)?.bytes.contentEquals(it) }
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

/** The storage key in a file of the app, for an app that has no Keychain. */
interface SpareKey {
    /** [SecretRead.Failed]: there is a file, and it cannot be read now. */
    fun read(): SecretRead
    fun write(key: ByteArray): Boolean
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
