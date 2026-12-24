package dev.streamdl.app.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// A file that is no preferences file any more (cut off, overwritten) can never be read again:
// it is replaced by an empty one, its values count as absent. A read that merely fails (I/O) is
// not this case and changes nothing.
private val Context.secretsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "secrets",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * Secrets stored encrypted.
 *
 * Each value is encrypted with AES-256-GCM using a key that lives in the Android Keystore
 * (never leaves it, not in backups); DataStore only holds `base64(iv || ciphertext)`.
 * Decrypted values are cached in memory for the life of the process. Never log a value.
 *
 * A read can end in four ways, and they are kept apart: the value; nothing stored; stored but
 * lost for good (the Keystore key is gone or another one, the stored text is damaged); or not
 * readable right now (the disk or the Keystore failed this time). Only the first two and the
 * third are remembered; after the fourth the next call tries again, and nothing is ever written
 * over a value because of it.
 *
 * The calls block for a short file read/write the first time: fine from any thread, but
 * prefer a background one.
 */
object SecureStore {
    private const val TAG = "StreamDL"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "streamdl.secrets.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private const val NAME_STREMIO_AUTH = "stremio_auth_key"
    private const val NAME_STORAGE_KEY = "storage_key"
    private const val STORAGE_KEY_BYTES = 32

    /** How often the data key is read again when the read failed for the moment, and the pause between. */
    private const val STORAGE_KEY_TRIES = 4
    private const val STORAGE_KEY_RETRY_MS = 250L

    /** The outcome of reading one secret. */
    private sealed interface Read {
        class Value(val value: String) : Read

        /** Nothing is stored under the name. */
        data object Absent : Read

        /** Something is stored, and it can never be decrypted again. */
        data object Lost : Read

        /** It could not be read this time. What is stored is untouched and may be fine. */
        data object Unavailable : Read
    }

    /** The stored value exists but will never decrypt (as opposed to: not right now). */
    private class LostException(message: String) : Exception(message)

    /** name -> decrypted value ("" = known to be absent or lost). */
    private val cache = ConcurrentHashMap<String, String>()
    private val lock = Any()

    /** The saved Stremio auth key, or null. */
    fun stremioAuthKey(context: Context): String? = secret(context, NAME_STREMIO_AUTH)

    /** Saves the Stremio auth key; null or blank removes it. */
    fun setStremioAuthKey(context: Context, key: String?): Boolean = setSecret(context, NAME_STREMIO_AUTH, key)

    /**
     * The app's data key for what the Rust core keeps on disk (`BridgeConfig.storageKey`): 32
     * random bytes, made on the first call and stored like every other secret here (encrypted
     * with the Keystore key). Never log it.
     *
     * A new key is made only when none is stored or the stored one is lost for good (a lost
     * Keystore key): what the core encrypted with the old one cannot be opened any more and
     * counts as absent (the user signs in again). When the stored key merely cannot be read
     * right now, it is tried a few more times and then null is returned: the stored key stays
     * and the next start reads it again. Null also when a new key could not be saved.
     *
     * What a run with null costs: the core starts with no key, so it cannot open what it stored
     * (the user looks signed out, unfinished downloads are not listed) and it keeps what it
     * would store in memory only. It does not delete or write over the encrypted files of
     * earlier runs (`stremio/env.rs::write_value`), so the next start that reads the key has
     * the login, the addons and the library again.
     */
    fun storageKey(context: Context): ByteArray? {
        synchronized(lock) {
            var tries = 0
            while (true) {
                when (val read = read(context, NAME_STORAGE_KEY)) {
                    is Read.Value -> {
                        val key = runCatching { Base64.decode(read.value, Base64.NO_WRAP) }.getOrNull()
                        if (key != null && key.size == STORAGE_KEY_BYTES) return key
                        // Decrypted, and it is no key: nothing to keep.
                        cache.remove(NAME_STORAGE_KEY)
                        break
                    }
                    Read.Absent, Read.Lost -> break
                    Read.Unavailable -> {
                        if (++tries >= STORAGE_KEY_TRIES) {
                            Log.e(TAG, "SecureStore: the data key cannot be read now; it is kept, this run stores no secrets")
                            return null
                        }
                        runCatching { Thread.sleep(STORAGE_KEY_RETRY_MS) }
                    }
                }
            }
            val fresh = ByteArray(STORAGE_KEY_BYTES).also { SecureRandom().nextBytes(it) }
            return if (setSecret(context, NAME_STORAGE_KEY, Base64.encodeToString(fresh, Base64.NO_WRAP))) fresh else null
        }
    }

    /**
     * Reads and decrypts the secret called [name]; null if there is none, if it is lost for good,
     * or if it cannot be read right now (then the next call reads again).
     */
    fun secret(context: Context, name: String): String? = (read(context, name) as? Read.Value)?.value

    private fun read(context: Context, name: String): Read {
        cached(name)?.let { return it }
        synchronized(lock) {
            cached(name)?.let { return it }
            val stored = try {
                runBlocking { context.applicationContext.secretsDataStore.data.first() }[stringPreferencesKey(name)]
            } catch (t: Throwable) {
                Log.w(TAG, "SecureStore: the store cannot be read now (${t.javaClass.simpleName})")
                return Read.Unavailable
            }
            if (stored == null) {
                cache[name] = ""
                return Read.Absent
            }
            return try {
                val value = decrypt(stored)
                cache[name] = value
                if (value.isEmpty()) Read.Absent else Read.Value(value)
            } catch (t: Throwable) {
                if (isLostForGood(t)) {
                    // A lost Keystore key (restored data, cleared credentials) or a damaged value.
                    Log.w(TAG, "SecureStore: a stored secret can no longer be decrypted (${t.javaClass.simpleName})")
                    cache[name] = ""
                    Read.Lost
                } else {
                    Log.w(TAG, "SecureStore: a stored secret cannot be decrypted now (${t.javaClass.simpleName})")
                    Read.Unavailable
                }
            }
        }
    }

    private fun cached(name: String): Read? = cache[name]?.let { if (it.isEmpty()) Read.Absent else Read.Value(it) }

    /**
     * True only for failures that cannot go away: the Keystore key does not exist or was
     * invalidated, the authentication tag does not match (another key, a changed value), the
     * stored text is not what [encrypt] writes. Everything else (the Keystore service not
     * answering, a provider or I/O error, an error nobody has classified) counts as "not now":
     * a wrong "lost" throws the data key away for good, a wrong "not now" keeps it.
     */
    private fun isLostForGood(error: Throwable): Boolean {
        val byType = error is LostException || error is AEADBadTagException || error is KeyPermanentlyInvalidatedException
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth++ < 8) {
            // The Keystore's own verdict, where it gives one (Android 13+).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && cause is android.security.KeyStoreException) {
                if (cause.isTransientFailure) return false
                return when (cause.numericErrorCode) {
                    android.security.KeyStoreException.ERROR_KEY_DOES_NOT_EXIST,
                    android.security.KeyStoreException.ERROR_KEY_CORRUPTED,
                    -> true
                    else -> byType
                }
            }
            cause = cause.cause
        }
        return byType
    }

    /**
     * Encrypts and saves the secret called [name]; null or blank removes it. False if it could
     * not be written (the Keystore or the disk failed): the stored value is then unchanged.
     */
    fun setSecret(context: Context, name: String, value: String?): Boolean {
        val clean = value?.trim()?.ifEmpty { null }
        synchronized(lock) {
            val saved = runCatching {
                val prefKey = stringPreferencesKey(name)
                val encrypted = clean?.let(::encrypt)
                runBlocking {
                    context.applicationContext.secretsDataStore.edit { prefs ->
                        if (encrypted == null) prefs.remove(prefKey) else prefs[prefKey] = encrypted
                    }
                }
            }.onFailure {
                Log.w(TAG, "SecureStore: could not save a secret (${it.javaClass.simpleName})")
            }.isSuccess
            // Only what is on disk: a value that was not saved would be gone after a restart.
            if (saved) cache[name] = clean.orEmpty()
            return saved
        }
    }

    /** The Keystore key, or null if there is none (it was never made, or it is gone). Throws when the Keystore fails. */
    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    /** The Keystore key, made if there is none. Only for encrypting: decrypting never makes a key. */
    private fun keyForEncrypting(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyForEncrypting()) // the Keystore picks a fresh random IV
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = try {
            Base64.decode(stored, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw LostException("not base64")
        }
        if (bytes.size <= IV_BYTES) throw LostException("too short")
        // No key under the alias: the one this value was encrypted with is gone.
        val key = existingKey() ?: throw LostException("no Keystore key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }
}
