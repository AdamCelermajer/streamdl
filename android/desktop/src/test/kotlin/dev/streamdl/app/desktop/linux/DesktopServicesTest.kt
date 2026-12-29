package dev.streamdl.app.desktop.linux

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopServicesTest {
    private fun TestBus.asked(end: String) = asked.filter { it.first.endsWith(end) }.map { it.second }

    @Test
    fun gnomeStaysAwakeUntilItIsLetGo() {
        TestBus.start()?.use { bus ->
            var next = 10L
            bus.play("org.gnome.SessionManager", "/org/gnome/SessionManager") { what, _ -> if (what.endsWith(".Inhibit")) "u" to listOf(next++) else "" to emptyList() }
            val awake = StayAwake(bus.app)
            awake.change(system = true, screen = false)
            awake.change(system = true, screen = true)
            assertEquals(listOf<Any>(4L, 12L), bus.asked(".Inhibit").map { it[3] })
            // (The new wish first, so that there is no moment without one.)
            assertEquals(listOf(listOf<Any>(10L)), bus.asked(".Uninhibit"))
            awake.change(system = false, screen = false)
            assertEquals(listOf<Any>(11L), bus.asked(".Uninhibit").last())
        }
    }

    @Test
    fun otherDesktopsHaveAnotherWay() {
        TestBus.start()?.use { bus ->
            bus.play("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver") { what, _ -> if (what.endsWith(".Inhibit")) "u" to listOf(3L) else "" to emptyList() }
            val awake = StayAwake(bus.app)
            awake.change(system = false, screen = true)
            awake.change(system = false, screen = false)
            assertEquals(listOf(listOf<Any>(3L)), bus.asked(".UnInhibit"))
        }
    }

    @Test
    fun withoutAnyDesktopNothingHappens() {
        TestBus.start()?.use { bus ->
            StayAwake(bus.app).run {
                change(system = true, screen = true)
                change(system = false, screen = false)
            }
            assertNull(Notices.of(bus.app, {}, {}))
            assertFails { Portal.pickFolder(bus.app, null, null) }
        }
    }

    @Test
    fun theFolderTheUserChose() {
        TestBus.start()?.use { bus ->
            var answer = 0L to mapOf("uris" to Variant("as", listOf("file:///home/me/My%20films")))
            bus.play(Portal.NAME, Portal.PATH) { what, words ->
                if (what.endsWith("Properties.Get")) return@play "v" to listOf(Variant("u", 4L))
                val token = ((words[2] as Map<*, *>)["handle_token"] as Variant).value
                val request = "${Portal.PATH}/request/${bus.app.ownName.drop(1).replace('.', '_')}/$token"
                bus.desktop.tell(request, Portal.REQUEST, "Response", "ua{sv}", answer.first, answer.second)
                "o" to listOf(request)
            }
            assertEquals(File("/home/me/My films"), Portal.pickFolder(bus.app, 0x1A2BL, File("/home/me")))
            val (owner, _, options) = bus.asked("OpenFile").single()
            assertEquals("x11:1a2b", owner)
            assertEquals(true, ((options as Map<*, *>)["directory"] as Variant).value)
            answer = 1L to emptyMap()
            assertNull(Portal.pickFolder(bus.app, null, null))
        }
    }

    @Test
    fun theNotificationStandsForTheClosedWindow() {
        TestBus.start()?.use { bus ->
            bus.play(NOTICES, "/org/freedesktop/Notifications") { what, _ ->
                when (what.substringAfterLast('.')) {
                    "GetCapabilities" -> "as" to listOf(listOf("body", "actions"))
                    "Notify" -> "u" to listOf(7L)
                    else -> "" to emptyList()
                }
            }
            val pressed = CopyOnWriteArrayList<String>()
            val notices = assertNotNull(Notices.of(bus.app, { pressed += "open" }, { pressed += "quit" }))
            notices.showRunning()
            fun press(id: Long, action: String) = bus.desktop.tell("/org/freedesktop/Notifications", NOTICES, "ActionInvoked", "us", id, action)
            press(8, "quit") // (Another program's.)
            press(7, "default")
            press(7, "quit")
            TestBus.until { pressed.size == 2 }
            assertEquals(listOf("open", "quit"), pressed.toList())
            notices.takeBack()
            assertEquals(listOf(listOf<Any>(7L)), bus.asked("CloseNotification"))
        }
    }

    @Test
    fun theMediaKeysReachThePlayer() {
        TestBus.start()?.use { bus ->
            val done = CopyOnWriteArrayList<String>()
            val keys = object : MediaKeys {
                override fun play() { done += "play" }
                override fun pause() { done += "pause" }
                override fun next() { done += "next" }
                override fun seekBy(ms: Long) { done += "seek $ms" }
                override fun stop() { done += "stop" }
                override fun raise() { done += "raise" }
            }
            val told = CopyOnWriteArrayList<List<Any>>()
            bus.desktop.listen(PATH, "org.freedesktop.DBus.Properties", "PropertiesChanged") { told += it }
            val controls = MediaControls(keys) { bus.app }
            val film = NowShown("A film", "", playing = true, durationMs = 90_000, canSeek = true, hasNext = false)
            controls.show(film, 1000)
            TestBus.until { told.size == 1 }
            fun ask(face: String, method: String, types: String = "", vararg words: Any) = bus.desktop.call(PLAYER, PATH, face, method, types, *words)
            ask("$PATH_FACE.Player", "PlayPause")
            ask("$PATH_FACE.Player", "Next")
            ask("$PATH_FACE.Player", "Seek", "x", 10_000_000L)
            assertEquals(listOf("pause", "seek 10000"), done.toList())
            val all = ask("org.freedesktop.DBus.Properties", "GetAll", "s", "$PATH_FACE.Player").first() as Map<*, *>
            assertEquals("Playing", (all["PlaybackStatus"] as Variant).value)
            assertEquals(Variant("s", "A film"), ((all["Metadata"] as Variant).value as Map<*, *>)["xesam:title"])
            // The place alone is not told; a change is.
            controls.show(film, 1000)
            controls.show(film.copy(playing = false, hasNext = true), 1000)
            TestBus.until { told.size == 2 }
            ask("$PATH_FACE.Player", "PlayPause")
            ask("$PATH_FACE.Player", "Next")
            assertEquals(listOf("play", "next"), done.takeLast(2))
            assertTrue(bus.desktop.has(PLAYER))
            controls.close()
            TestBus.until { !bus.desktop.has(PLAYER) }
            assertFalse(bus.desktop.has(PLAYER))
            // (The player can still have one word to say.)
            controls.show(film, 2000)
        }
    }

    private companion object {
        const val NOTICES = "org.freedesktop.Notifications"
        const val PATH = "/org/mpris/MediaPlayer2"
        const val PATH_FACE = "org.mpris.MediaPlayer2"
        const val PLAYER = "org.mpris.MediaPlayer2.streamdl"
    }
}
