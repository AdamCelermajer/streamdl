@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.streamdl.app.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileManager
import platform.Foundation.NSMutableDictionary
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * The iOS Keychain in place of the Android Keystore (docs/IOS_DESIGN.md 5.2): the 32-byte
 * storage key, as a generic password of this app. Readable after the first unlock (a background URLSession can relaunch the app while the phone is locked) and never synced or
 * moved to another device.
 */
internal object Keychain : SecretStore {
    private const val SERVICE = "io.github.adamcelermajer.streamdl"
    private const val STORAGE = "storage_key"

    /**
     * The app's data key (32 random bytes), made once ([SecretRules.storageKey]). An app that is signed
     * without a Keychain has it in [KeyFile]. Null when it cannot be read now: then nothing secret is
     * written to disk in this run (Rust's `Ctx::seal`), and the stored key stays for the next.
     */
    fun storageKey(): ByteArray? = SecretRules.storageKey(this, STORAGE, KeyFile, KeyFile::sealedBefore) {
        val key = ByteArray(SecretRules.STORAGE_KEY_SIZE)
        val ok = key.usePinned { SecRandomCopyBytes(kSecRandomDefault, key.size.toULong(), it.addressOf(0)) } == errSecSuccess
        key.takeIf { ok }
    }

    override fun read(account: String): SecretRead = memScoped {
        val query = dictionary(
            kSecClass to ns(kSecClassGenericPassword),
            kSecAttrService to SERVICE,
            kSecAttrAccount to account,
            kSecReturnData to NSNumber(bool = true),
            kSecMatchLimit to ns(kSecMatchLimitOne),
        )
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query, result.ptr)
        CFRelease(query)
        when (status) {
            errSecSuccess -> (CFBridgingRelease(result.value) as? NSData)?.let { SecretRead.Found(it.toByteArray()) }
                ?: SecretRead.Failed(status)
            errSecItemNotFound -> SecretRead.NotFound
            else -> SecretRead.Failed(status)
        }
    }

    override fun update(account: String, value: ByteArray): Int {
        val match = match(account)
        val changes = dictionary(
            kSecValueData to value.toNSData(),
            kSecAttrAccessible to ns(kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly),
        )
        val status = SecItemUpdate(match, changes)
        CFRelease(match)
        CFRelease(changes)
        return status
    }

    override fun add(account: String, value: ByteArray): Int {
        val item = dictionary(
            kSecClass to ns(kSecClassGenericPassword),
            kSecAttrService to SERVICE,
            kSecAttrAccount to account,
            kSecAttrAccessible to ns(kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly),
            kSecValueData to value.toNSData(),
        )
        val status = SecItemAdd(item, null)
        CFRelease(item)
        return status
    }

    override fun delete(account: String): Int {
        val match = match(account)
        val status = SecItemDelete(match)
        CFRelease(match)
        return status
    }

    private fun match(account: String): CFDictionaryRef =
        dictionary(kSecClass to ns(kSecClassGenericPassword), kSecAttrService to SERVICE, kSecAttrAccount to account)

    /** A CFString constant as an NSString (toll-free bridged). */
    private fun ns(ref: CFStringRef?): NSString = CFBridgingRelease(CFRetain(ref)) as NSString

    /** A CFDictionary the caller releases. */
    private fun dictionary(vararg pairs: Pair<CFStringRef?, Any>): CFDictionaryRef {
        val d = NSMutableDictionary()
        for ((key, value) in pairs) d.setObject(value, forKey = ns(key))
        return CFBridgingRetain(d)!!.reinterpret()
    }
}

/**
 * The storage key beside the data it seals. Only this app can read the folder, the phone encrypts it until
 * the first unlock, and no backup has it ([IosFolders.create]).
 */
internal object KeyFile : SpareKey {
    private val path get() = "${IosFolders.data}/storage.key"

    override fun read(): SecretRead {
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return SecretRead.NotFound
        return NSData.dataWithContentsOfFile(path)?.let { SecretRead.Found(it.toByteArray()) } ?: SecretRead.Failed(0)
    }

    override fun write(key: ByteArray): Boolean = key.toNSData().writeToFile(
        path, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, error = null,
    )

    /** The login and the library are files only where there was a key (rust/bridge/src/stremio/env.rs). */
    fun sealedBefore(): Boolean =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath("${IosFolders.data}/stremio", error = null).orEmpty().any { (it as? String)?.endsWith(".json") == true }
}

internal fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
