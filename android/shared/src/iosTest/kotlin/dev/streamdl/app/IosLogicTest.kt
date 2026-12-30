package dev.streamdl.app

import dev.streamdl.app.platform.IosFolders
import dev.streamdl.app.platform.KeyFile
import dev.streamdl.app.platform.Keychain
import dev.streamdl.app.platform.SecretRead
import dev.streamdl.app.platform.SecretRules
import dev.streamdl.app.platform.UserDefaultsStore
import dev.streamdl.app.player.PlayerPrefs
import dev.streamdl.app.player.SubtitleSize
import dev.streamdl.app.player.endTolerance
import dev.streamdl.app.player.failedAtTheEnd
import dev.streamdl.app.player.languageCode
import dev.streamdl.app.player.sanitizeHeaders
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.Foundation.NSFileManager

/** Logic of the iOS app that runs on the simulator (`:shared:iosSimulatorArm64Test`). */
class IosLogicTest {
    @Test
    fun addonLanguagesBecomeTwoLetterCodes() {
        assertEquals("en", languageCode("eng"))
        assertEquals("pl", languageCode("pol"))
        assertEquals("pt", languageCode("pt-br"))
        assertEquals("de", languageCode("German"))
        assertEquals("xx", languageCode("xx"))
    }

    @Test
    fun settingsAreKeptInUserDefaults() {
        val store = UserDefaultsStore("ios-logic-test")
        store.putString("a", "b")
        assertEquals("b", store.getString("a"))
        store.putString("a", null)
        assertNull(store.getString("a"))
        assertTrue(store.getBoolean("flag", true))
        store.putBoolean("flag", false)
        assertFalse(store.getBoolean("flag", true))

        val prefs = PlayerPrefs(store)
        prefs.subtitleStyle = prefs.subtitleStyle.copy(size = SubtitleSize.XL)
        assertEquals(SubtitleSize.XL, PlayerPrefs(UserDefaultsStore("ios-logic-test")).subtitleStyle.size)
    }

    @Test
    fun theEndRulesOfThePlayer() {
        val hour = 3_600_000L
        assertTrue(failedAtTheEnd(hour - 5_000, hour))
        assertFalse(failedAtTheEnd(hour / 2, hour))
        assertTrue(endTolerance(hour) > 0)
    }

    @Test
    fun headersVlcCannotSendAreTold() {
        val headers = sanitizeHeaders(mapOf("User-Agent" to "x", "Referer" to "https://a", "Cookie" to "c"))
        assertEquals(listOf("User-Agent", "Referer", "Cookie"), headers.map { it.first })
    }
}

/** The OSStatus values [dev.streamdl.app.platform.SecretRules] names are Security's. */
class KeychainStatusTest {
    @Test
    fun theStatusCodesAreSecuritys() {
        assertEquals(platform.Security.errSecSuccess, SecretRules.OK)
        assertEquals(platform.Security.errSecItemNotFound, SecretRules.NOT_FOUND)
        assertEquals(platform.Security.errSecDuplicateItem, SecretRules.DUPLICATE)
        assertEquals(platform.Security.errSecMissingEntitlement, SecretRules.NO_RIGHT)
        assertEquals(platform.Security.errSecInteractionNotAllowed, SecretRules.LOCKED)
    }
}

/** The storage key on the simulator. The tests are a program without the rights of a signed app: the login has to stay there, too. */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
class StorageKeyTest {
    private val file get() = "${IosFolders.data}/storage.key"

    @BeforeTest
    fun folders() {
        IosFolders.create()
        NSFileManager.defaultManager.removeItemAtPath(file, error = null)
    }

    @AfterTest
    fun tidy() {
        NSFileManager.defaultManager.removeItemAtPath(file, error = null)
    }

    @Test
    fun theNextStartHasTheSameKey() {
        val first = assertNotNull(Keychain.storageKey())
        println("the key is in ${if (KeyFile.read() is SecretRead.Found) "the file" else "the Keychain"}")
        assertEquals(SecretRules.STORAGE_KEY_SIZE, first.size)
        assertContentEquals(first, Keychain.storageKey())
    }

    @Test
    fun theFileKeepsTheKey() {
        assertTrue(KeyFile.read() is SecretRead.NotFound)
        val key = ByteArray(SecretRules.STORAGE_KEY_SIZE) { it.toByte() }
        assertTrue(KeyFile.write(key))
        assertContentEquals(key, (KeyFile.read() as SecretRead.Found).bytes)
        assertContentEquals(key, Keychain.storageKey())
    }
}
