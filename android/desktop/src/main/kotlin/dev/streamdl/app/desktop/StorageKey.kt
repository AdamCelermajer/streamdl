package dev.streamdl.app.desktop

import com.sun.jna.platform.win32.Crypt32Util
import dev.streamdl.app.desktop.linux.DBus
import dev.streamdl.app.desktop.linux.SecretService
import dev.streamdl.app.desktop.mac.Keychain
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.SecureRandom

/**
 * The key that seals the app's secrets on disk (docs/CONTRACT.md), itself locked by the system for
 * this user. Null: it cannot be had, and nothing secret is written in this run.
 */
internal object StorageKey {
    private const val SIZE = 32

    /** The user has to know: without a keyring the sign-in lasts as long as the app runs. (Only Linux can be without one.) */
    val isMissing = MutableStateFlow(false)

    fun get(): ByteArray? = when (Os.current) {
        Os.WINDOWS -> runCatching { windows(Folders.data.resolve("key")) }.getOrNull()
        Os.MAC -> runCatching { (if (Folders.all == null) Keychain() else Keychain("io.github.adamcelermajer.streamdl.test")).storageKey() }.getOrNull()
        Os.LINUX -> runCatching { DBus.session()?.let { SecretService(it, if (Folders.all == null) "streamdl" else "streamdl-test").storageKey() } }.getOrNull().also { isMissing.value = it == null }
    }

    private fun windows(file: File): ByteArray? {
        // One that cannot be read is never replaced: with a new key all that the old one has sealed is lost.
        if (file.exists()) return Crypt32Util.cryptUnprotectData(file.readBytes()).takeIf { it.size == SIZE }
        val key = ByteArray(SIZE).also(SecureRandom()::nextBytes)
        file.parentFile.mkdirs()
        file.writeBytes(Crypt32Util.cryptProtectData(key))
        return key.takeIf { Crypt32Util.cryptUnprotectData(file.readBytes()).contentEquals(it) }
    }
}
