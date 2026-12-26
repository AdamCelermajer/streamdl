package dev.streamdl.app.desktop.mac

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import dev.streamdl.app.platform.SecretRead
import dev.streamdl.app.platform.SecretRules
import dev.streamdl.app.platform.SecretStore
import java.security.SecureRandom

/**
 * The user's login keychain on macOS, for what this app keeps under [service] ([SecretRules] says how).
 *
 * macOS gives an item only to the program that made it. A new version signed without a developer's
 * certificate counts as another program: at its first start macOS asks the user, and does not refuse.
 * Whoever says no goes on without the key in that run; the item stays and the next start asks again.
 */
internal class Keychain(private val service: String = "io.github.adamcelermajer.streamdl") : SecretStore {
    fun storageKey(): ByteArray? = SecretRules.storageKey(this, "storage_key") { ByteArray(SecretRules.STORAGE_KEY_SIZE).also(SecureRandom()::nextBytes) }

    override fun read(account: String): SecretRead = released {
        val query = item(account)
        cf.CFDictionarySetValue(query, constant("kSecReturnData"), constant("kCFBooleanTrue"))
        cf.CFDictionarySetValue(query, constant("kSecMatchLimit"), constant("kSecMatchLimitOne"))
        val result = PointerByReference()
        when (val status = security.SecItemCopyMatching(query, result)) {
            SecretRules.OK -> result.value?.let { data -> own(data); SecretRead.Found(cf.CFDataGetBytePtr(data)?.getByteArray(0, cf.CFDataGetLength(data).toInt()) ?: ByteArray(0)) }
                ?: SecretRead.Failed(status)
            SecretRules.NOT_FOUND -> SecretRead.NotFound
            else -> SecretRead.Failed(status)
        }
    }

    override fun update(account: String, value: ByteArray): Int = released {
        val changes = dictionary()
        cf.CFDictionarySetValue(changes, constant("kSecValueData"), data(value))
        security.SecItemUpdate(item(account), changes)
    }

    override fun add(account: String, value: ByteArray): Int = released {
        val item = item(account)
        // What the user reads when macOS asks.
        cf.CFDictionarySetValue(item, constant("kSecAttrLabel"), text("StreamDL"))
        cf.CFDictionarySetValue(item, constant("kSecValueData"), data(value))
        security.SecItemAdd(item, null)
    }

    override fun delete(account: String): Int = released { security.SecItemDelete(item(account)) }

    // ---- CoreFoundation ----------------------------------------------------------------------

    /** The objects made in one call: all are given back at its end. */
    private class Made {
        val objects = ArrayList<Pointer>()

        fun own(made: Pointer): Pointer = made.also(objects::add)
        fun text(text: String): Pointer = own(cf.CFStringCreateWithCString(null, text, UTF_8))
        fun data(bytes: ByteArray): Pointer = own(cf.CFDataCreate(null, bytes, bytes.size.toLong()))
        fun dictionary(): Pointer = own(cf.CFDictionaryCreateMutable(null, 0, coreFoundation.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"), coreFoundation.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks")))
    }

    private inline fun <T> released(work: Made.() -> T): T {
        val made = Made()
        try {
            return made.work()
        } finally {
            made.objects.forEach(cf::CFRelease)
        }
    }

    private fun Made.item(account: String): Pointer = dictionary().also {
        cf.CFDictionarySetValue(it, constant("kSecClass"), constant("kSecClassGenericPassword"))
        cf.CFDictionarySetValue(it, constant("kSecAttrService"), text(service))
        cf.CFDictionarySetValue(it, constant("kSecAttrAccount"), text(account))
    }

    @Suppress("FunctionName")
    private interface CoreFoundation : Library {
        fun CFRelease(cf: Pointer)
        fun CFStringCreateWithCString(allocator: Pointer?, text: String, encoding: Int): Pointer
        fun CFDataCreate(allocator: Pointer?, bytes: ByteArray, length: Long): Pointer
        fun CFDataGetLength(data: Pointer): Long
        fun CFDataGetBytePtr(data: Pointer): Pointer?
        fun CFDictionaryCreateMutable(allocator: Pointer?, capacity: Long, keys: Pointer, values: Pointer): Pointer
        fun CFDictionarySetValue(dictionary: Pointer, key: Pointer, value: Pointer)
    }

    @Suppress("FunctionName")
    private interface Security : Library {
        fun SecItemCopyMatching(query: Pointer, result: PointerByReference): Int
        fun SecItemUpdate(query: Pointer, changes: Pointer): Int
        fun SecItemAdd(item: Pointer, result: PointerByReference?): Int
        fun SecItemDelete(query: Pointer): Int
    }

    private companion object {
        const val UTF_8 = 0x08000100
        val coreFoundation: NativeLibrary by lazy { NativeLibrary.getInstance("CoreFoundation") }
        val cf: CoreFoundation by lazy { Native.load("CoreFoundation", CoreFoundation::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")) }
        val security: Security by lazy { Native.load("Security", Security::class.java) }

        /** `kSecClass` and the like (a CoreFoundation constant is found from Security too). */
        fun constant(name: String): Pointer = NativeLibrary.getInstance("Security").getGlobalVariableAddress(name).getPointer(0)
    }
}
