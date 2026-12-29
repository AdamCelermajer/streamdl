package dev.streamdl.app.desktop.linux

/**
 * Keeps the computer from sleeping by itself, and with `screen` its screen from going dark. Every desktop has its own way; the
 * first that answers is taken. When the app ends, however it does, the desktop forgets the wish.
 */
internal class StayAwake(private val bus: DBus) {
    private var release: (() -> Unit)? = null

    fun change(system: Boolean, screen: Boolean) {
        val before = release
        release = if (system || screen) hold(screen) else null
        before?.let { runCatching(it) }
    }

    private fun hold(screen: Boolean): (() -> Unit)? {
        val why = if (screen) "A video is playing" else "Videos are being downloaded"
        for (way in listOf(::gnome, ::others, ::portal)) runCatching { way(why, screen) }.getOrNull()?.let { return it }
        return null
    }

    private fun gnome(why: String, screen: Boolean): () -> Unit {
        val face = "org.gnome.SessionManager"
        val held = bus.call(face, "/org/gnome/SessionManager", face, "Inhibit", "susu", "streamdl", 0L, why, flags(screen)).first()
        return { bus.call(face, "/org/gnome/SessionManager", face, "Uninhibit", "u", held) }
    }

    /** KDE and most of the smaller ones. */
    private fun others(why: String, screen: Boolean): () -> Unit {
        val face = if (screen) "org.freedesktop.ScreenSaver" else "org.freedesktop.PowerManagement.Inhibit"
        val to = if (screen) face else "org.freedesktop.PowerManagement"
        val path = if (screen) "/org/freedesktop/ScreenSaver" else "/org/freedesktop/PowerManagement/Inhibit"
        val held = bus.call(to, path, face, "Inhibit", "ss", "StreamDL", why).first()
        return { bus.call(to, path, face, "UnInhibit", "u", held) }
    }

    private fun portal(why: String, screen: Boolean): () -> Unit {
        val held = bus.call(Portal.NAME, Portal.PATH, "org.freedesktop.portal.Inhibit", "Inhibit", "sua{sv}", "", flags(screen), mapOf("reason" to Variant("s", why))).first() as String
        return { bus.call(Portal.NAME, held, Portal.REQUEST, "Close") }
    }

    /** (The same numbers with GNOME and the portal.) */
    private fun flags(screen: Boolean) = if (screen) SLEEP or DARK else SLEEP

    private companion object {
        const val SLEEP = 4L
        const val DARK = 8L
    }
}
