package dev.streamdl.app.desktop.linux

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DBusTest {
    @Test
    fun typesAreSplit() {
        assertEquals(listOf("s", "a{sv}", "(oayays)", "aa{s(iu)}", "u"), DBus.typesOf("sa{sv}(oayays)aa{s(iu)}u"))
    }

    @Test
    fun theSocketIsFoundInAnAddress() {
        assertEquals("/run/user/1000/bus", DBus.pathOf("unix:path=/run/user/1000/bus,guid=12"))
        assertEquals("/a b", DBus.pathOf("tcp:host=x;unix:path=/a%20b"))
        assertNull(DBus.pathOf("unix:abstract=/tmp/dbus-1"))
    }

    @Test
    fun everythingComesBackAsItWasSent() {
        TestBus.start()?.use { bus ->
            bus.play("test.Echo", "/echo") { what, words -> if (what == "test.Echo.Same") "ybnqiuxtdsogvasaua(sx)a{sv}a{ss}(oayays)" to words else null }
            val words = listOf<Any>(
                (-3).toByte(), true, -300, 60_000, -70_000, 4_000_000_000L, -5_000_000_000L, 9L, 0.25, "Zażółć \"1\"", "/a/b", "a{sv}",
                Variant("(sb)", listOf("x", false)), listOf("a", "bcd", ""), emptyList<Long>(), listOf(listOf("s", 7L), listOf("longer one", -1L)),
                mapOf("one" to Variant("u", 1L), "two" to Variant("as", listOf("x"))), emptyMap<String, String>(),
            )
            val same = bus.app.call("test.Echo", "/echo", "test.Echo", "Same", "ybnqiuxtdsogvasaua(sx)a{sv}a{ss}(oayays)", *words.toTypedArray(), listOf("/s", ByteArray(0), byteArrayOf(1, 2, 3), "t"))
            assertEquals(words, same.dropLast(1))
            assertContentEquals(byteArrayOf(1, 2, 3), (same.last() as List<*>)[2] as ByteArray)
        }
    }

    @Test
    fun aRefusalIsToldAndSilenceEnds() {
        TestBus.start()?.use { bus ->
            bus.play("test.No", "/no") { what, _ -> if (what.endsWith("Slow")) "".also { Thread.sleep(1000) } to emptyList() else null }
            assertTrue(assertFailsWith<DBusError> { bus.app.call("test.No", "/no", "test.No", "What") }.name.endsWith("UnknownMethod"))
            assertTrue(assertFailsWith<DBusError> { bus.app.call("test.Nobody", "/", "test.No", "What") }.name.endsWith("ServiceUnknown"))
            assertFailsWith<IOException> { bus.app.call("test.No", "/no", "test.No", "Slow", waitMs = 100) }
        }
    }

    @Test
    fun signalsAreHeardUntilClosed() {
        TestBus.start()?.use { bus ->
            val heard = CopyOnWriteArrayList<List<Any>>()
            val ear = bus.app.listen("/a", "test.Face", "Rang") { heard += it }
            bus.desktop.tell("/b", "test.Face", "Rang", "s", "of another object")
            bus.desktop.tell("/a", "test.Face", "Rang", "su", "hello", 5L)
            TestBus.until { heard.isNotEmpty() }
            ear.close()
            bus.desktop.tell("/a", "test.Face", "Rang", "s", "too late")
            Thread.sleep(100)
            assertEquals(listOf(listOf<Any>("hello", 5L)), heard.toList())
        }
    }
}
