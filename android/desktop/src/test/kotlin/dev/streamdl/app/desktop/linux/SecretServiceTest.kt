package dev.streamdl.app.desktop.linux

import dev.streamdl.app.platform.SecretRead
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SecretServiceTest {
    /** A keyring as the ones of GNOME and KDE behave. [tells]: what is in it can be found while it is locked. */
    private class Keyring(val bus: TestBus, var locked: Boolean = false, val tells: Boolean = true, var userSaysYes: Boolean = true, var exists: Boolean = true) {
        var secret: String? = null
        var made = 0

        init {
            bus.play("org.freedesktop.secrets", ROOT, RING, ITEM, PROMPT) { what, words ->
                when (what.removePrefix("org.freedesktop.")) {
                    "Secret.Service.OpenSession" -> "vo" to listOf(Variant("s", ""), "/session")
                    "Secret.Service.ReadAlias" -> "o" to listOf(if (exists) RING else "/")
                    "Secret.Service.CreateCollection" -> "oo" to listOf("/", PROMPT)
                    "Secret.Service.SearchItems" -> "aoao" to when {
                        secret == null || locked && !tells -> listOf(emptyList<String>(), emptyList())
                        locked -> listOf(emptyList(), listOf(ITEM))
                        else -> listOf(listOf(ITEM), emptyList())
                    }
                    "Secret.Service.Unlock" -> "aoo" to if (locked) listOf(emptyList<String>(), PROMPT) else listOf(words[0], "/")
                    "Secret.Prompt.Prompt" -> {
                        if (userSaysYes) {
                            locked = false
                            exists = true
                        }
                        bus.desktop.tell(PROMPT, "org.freedesktop.Secret.Prompt", "Completed", "bv", !userSaysYes, Variant("o", RING))
                        "" to emptyList()
                    }
                    "DBus.Properties.Get" -> "v" to listOf(Variant("b", locked))
                    "Secret.Collection.CreateItem" -> {
                        if (locked) return@play null
                        made++
                        secret = ((words[1] as List<*>)[2] as ByteArray).decodeToString()
                        "oo" to listOf(ITEM, "/")
                    }
                    "Secret.Item.GetSecret" -> if (locked) null else "(oayays)" to listOf(listOf("/session", ByteArray(0), secret!!.encodeToByteArray(), "text/plain"))
                    "Secret.Item.Delete" -> "o" to listOf("/").also { secret = null }
                    else -> null
                }
            }
        }

        fun ask() = SecretService(bus.app, "test", patienceMs = 5000)
    }

    @Test
    fun theKeyIsMadeOnceAndStays() {
        TestBus.start()?.use { bus ->
            val keyring = Keyring(bus)
            val first = assertNotNull(keyring.ask().storageKey())
            assertEquals(32, first.size)
            assertContentEquals(first, keyring.ask().storageKey())
            assertEquals(1, keyring.made)
            val about = bus.asked.first { it.first.endsWith("CreateItem") }.second[0] as Map<*, *>
            assertEquals(mapOf("application" to "test", "account" to "storage_key"), (about["org.freedesktop.Secret.Item.Attributes"] as Variant).value)
        }
    }

    @Test
    fun aLockedKeyringIsOpenedFirst() {
        for (tells in listOf(true, false)) TestBus.start()?.use { bus ->
            val keyring = Keyring(bus, tells = tells)
            val first = assertNotNull(keyring.ask().storageKey())
            keyring.locked = true
            assertContentEquals(first, keyring.ask().storageKey())
            assertEquals(1, keyring.made)
        }
    }

    @Test
    fun whoSaysNoGoesOnWithoutAKeyAndLosesNone() {
        for (tells in listOf(true, false)) TestBus.start()?.use { bus ->
            val keyring = Keyring(bus, tells = tells)
            val first = assertNotNull(keyring.ask().storageKey())
            keyring.locked = true
            keyring.userSaysYes = false
            assertNull(keyring.ask().storageKey())
            assertEquals(1, keyring.made)
            keyring.userSaysYes = true
            assertContentEquals(first, keyring.ask().storageKey())
        }
    }

    @Test
    fun theFirstKeyringIsMadeWithTheUser() {
        TestBus.start()?.use { bus ->
            assertNotNull(Keyring(bus, exists = false).ask().storageKey())
        }
    }

    @Test
    fun whatIsNoKeyIsNotReplaced() {
        TestBus.start()?.use { bus ->
            val keyring = Keyring(bus)
            keyring.secret = "010203"
            assertNull(keyring.ask().storageKey())
            keyring.secret = "no number"
            assertIs<SecretRead.Failed>(keyring.ask().read("storage_key"))
            assertNull(keyring.ask().storageKey())
            assertEquals(0, keyring.made)
        }
    }

    @Test
    fun withoutAKeyringThereIsNoKey() {
        TestBus.start()?.use { bus -> assertNull(SecretService(bus.app).storageKey()) }
    }

    private companion object {
        const val ROOT = "/org/freedesktop/secrets"
        const val RING = "$ROOT/collection/login"
        const val ITEM = "$RING/1"
        const val PROMPT = "$ROOT/prompt/p1"
    }
}
