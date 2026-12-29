package dev.streamdl.app.desktop.linux

import dev.streamdl.app.platform.SecretRead
import dev.streamdl.app.platform.SecretRules
import dev.streamdl.app.platform.SecretStore
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The user's keyring on Linux (GNOME's, KDE's and others: specifications.freedesktop.org/secret-service), for what the app
 * keeps under [application]. [SecretRules] says how. A keyring that is locked asks the user for its password; whoever says no goes on without
 * the key in that run, and what is in the keyring stays as it is.
 */
internal class SecretService(private val bus: DBus, private val application: String = "streamdl", private val patienceMs: Long = 180_000) : SecretStore {
    private val session by lazy { (ask(ROOT, SERVICE, "OpenSession", "sv", "plain", Variant("s", ""))[1] as String) }

    fun storageKey(): ByteArray? = SecretRules.storageKey(this, "storage_key") { ByteArray(SecretRules.STORAGE_KEY_SIZE).also(SecureRandom()::nextBytes) }

    override fun read(account: String): SecretRead = runCatching {
        val item = find(account) ?: return SecretRead.NotFound
        val secret = ask(item, "$NAME.Item", "GetSecret", "o", session).first() as List<*>
        SecretRead.Found((secret[2] as ByteArray).decodeToString().hexToByteArray())
    }.getOrElse { SecretRead.Failed(FAILED) }

    override fun update(account: String, value: ByteArray): Int = status {
        if (find(account) == null) SecretRules.NOT_FOUND else store(account, value)
    }

    override fun add(account: String, value: ByteArray): Int = status { store(account, value) }

    override fun delete(account: String): Int = status {
        val item = find(account) ?: return@status SecretRules.NOT_FOUND
        finish(ask(item, "$NAME.Item", "Delete").first() as String)
        SecretRules.OK
    }

    private fun store(account: String, value: ByteArray): Int {
        var keyring = keyring()
        if (keyring == NOTHING) {
            val made = ask(ROOT, SERVICE, "CreateCollection", "a{sv}s", mapOf("$NAME.Collection.Label" to Variant("s", "Default keyring")), "default")
            keyring = (made[0] as String).takeIf { it != NOTHING } ?: finish(made[1] as String).value as String
        }
        open(keyring)
        val about = mapOf("$NAME.Item.Label" to Variant("s", "StreamDL"), "$NAME.Item.Attributes" to Variant("a{ss}", attributes(account)))
        // (As text: some keyrings show, and keep, nothing else well.)
        val secret = listOf(session, ByteArray(0), value.toHexString().encodeToByteArray(), "text/plain")
        finish(ask(keyring, "$NAME.Collection", "CreateItem", "a{sv}(oayays)b", about, secret, true)[1] as String)
        return SecretRules.OK
    }

    /** The unlocked item. Null: there is none, and that is certain. */
    private fun find(account: String): String? {
        fun search() = ask(ROOT, SERVICE, "SearchItems", "a{ss}", attributes(account)).map { (it as List<*>).firstOrNull() as String? }
        val (free, locked) = search()
        if (free != null) return free
        if (locked != null) return locked.also(::open)
        // (Not every keyring tells what is in it while it is locked.)
        val keyring = keyring()
        if (keyring == NOTHING || !isLocked(keyring)) return null
        open(keyring)
        return search().firstNotNullOfOrNull { it }
    }

    private fun attributes(account: String) = mapOf("application" to application, "account" to account)
    private fun keyring() = ask(ROOT, SERVICE, "ReadAlias", "s", "default").first() as String
    private fun isLocked(path: String) = (bus.call(KEYRING, path, "org.freedesktop.DBus.Properties", "Get", "ss", "$NAME.Collection", "Locked").first() as Variant).value == true

    private fun open(path: String) {
        val (open, prompt) = ask(ROOT, SERVICE, "Unlock", "ao", listOf(path))
        if ((open as List<*>).isEmpty()) finish(prompt as String)
    }

    /** Lets the keyring ask the user, if it has to, and waits for the answer. */
    private fun finish(prompt: String): Variant {
        if (prompt == NOTHING) return Variant("s", "")
        val answer = CompletableFuture<List<Any>>()
        bus.listen(prompt, "$NAME.Prompt", "Completed") { answer.complete(it) }.use {
            ask(prompt, "$NAME.Prompt", "Prompt", "s", "")
            val (dismissed, result) = answer.get(patienceMs, TimeUnit.MILLISECONDS)
            if (dismissed == true) throw IOException("the user said no")
            return result as Variant
        }
    }

    private fun ask(path: String, face: String, method: String, types: String = "", vararg words: Any) = bus.call(KEYRING, path, face, method, types, *words, waitMs = 25_000)

    private inline fun status(work: () -> Int) = runCatching(work).getOrDefault(FAILED)

    private companion object {
        /** Who answers, and how what he understands begins. */
        const val KEYRING = "org.freedesktop.secrets"
        const val NAME = "org.freedesktop.Secret"
        const val ROOT = "/org/freedesktop/secrets"
        const val SERVICE = "$NAME.Service"
        const val NOTHING = "/"
        const val FAILED = -1
    }
}
