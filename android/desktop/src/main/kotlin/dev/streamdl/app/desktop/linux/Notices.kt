package dev.streamdl.app.desktop.linux

/**
 * The desktop's notifications. Where there is no place for an icon beside the clock (GNOME), one of them stands for the app
 * while its window is closed, with the choices the icon would have.
 */
internal class Notices(private val bus: DBus, private val open: () -> Unit, private val quit: () -> Unit) {
    @Volatile
    private var running = 0L

    init {
        bus.listen(PATH, NAME, "ActionInvoked") { (id, action) ->
            if (id == running) if (action == "quit") quit() else open()
        }
    }

    /** It stays until [takeBack]. */
    fun showRunning() {
        running = show("StreamDL is still downloading", "It closes by itself when it is done.", listOf("default", "Open", "open", "Open", "quit", "Quit"), stays = true)
    }

    fun showFinished(name: String) {
        show("Downloaded", name, emptyList(), stays = false)
    }

    fun takeBack() {
        runCatching { if (running != 0L) bus.call(NAME, PATH, NAME, "CloseNotification", "u", running) }
        running = 0
    }

    private fun show(title: String, text: String, actions: List<String>, stays: Boolean): Long {
        val hints = buildMap {
            put("desktop-entry", Variant("s", "streamdl"))
            if (stays) put("resident", Variant("b", true))
        }
        // (Some read the text as HTML.)
        val plain = text.replace("&", "&amp;").replace("<", "&lt;")
        return bus.call(NAME, PATH, NAME, "Notify", "susssasa{sv}i", "StreamDL", 0L, "streamdl", title, plain, actions, hints, if (stays) 0 else -1).first() as Long
    }

    companion object {
        private const val NAME = "org.freedesktop.Notifications"
        private const val PATH = "/org/freedesktop/Notifications"

        /** Null: this desktop shows none, or none that can be pressed. */
        fun of(bus: DBus?, open: () -> Unit, quit: () -> Unit): Notices? = runCatching {
            val can = bus!!.call(NAME, PATH, NAME, "GetCapabilities").first() as List<*>
            if ("actions" in can) Notices(bus, open, quit) else null
        }.getOrNull()
    }
}
