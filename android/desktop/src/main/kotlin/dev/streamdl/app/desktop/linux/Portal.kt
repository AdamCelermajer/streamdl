package dev.streamdl.app.desktop.linux

import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** What a desktop does for any program (flatpak.github.io/xdg-desktop-portal), here its own dialog for choosing a folder. */
internal object Portal {
    const val NAME = "org.freedesktop.portal.Desktop"
    const val PATH = "/org/freedesktop/portal/desktop"
    const val REQUEST = "org.freedesktop.portal.Request"
    private const val CHOOSER = "org.freedesktop.portal.FileChooser"

    /** The first version of it that can choose folders. */
    private const val WITH_FOLDERS = 3L

    /**
     * Waits for the user. [owner]: the X11 window it belongs to. A result of null: nothing was chosen. Throws where the desktop
     * has no such dialog.
     */
    fun pickFolder(bus: DBus, owner: Long?, start: File?): File? {
        val version = (bus.call(NAME, PATH, "org.freedesktop.DBus.Properties", "Get", "ss", CHOOSER, "version", waitMs = 25_000).first() as Variant).value as Long
        if (version < WITH_FOLDERS) throw UnsupportedOperationException()
        val token = "streamdl" + UUID.randomUUID().toString().replace("-", "")
        val request = "$PATH/request/${bus.ownName.removePrefix(":").replace('.', '_')}/$token"
        val options = buildMap {
            put("handle_token", Variant("s", token))
            put("directory", Variant("b", true))
            if (start != null) put("current_folder", Variant("ay", start.path.encodeToByteArray() + 0))
        }
        val answer = CompletableFuture<List<Any>>()
        // (Before it is asked: the answer could come first.)
        return bus.listen(request, REQUEST, "Response") { answer.complete(it) }.use {
            bus.call(NAME, PATH, CHOOSER, "OpenFile", "ssa{sv}", owner?.let { "x11:%x".format(it) }.orEmpty(), "Choose a folder", options)
            val (code, results) = answer.get()
            if (code != 0L) return null
            val chosen = ((results as Map<*, *>)["uris"] as? Variant)?.value as? List<*>
            (chosen?.firstOrNull() as? String)?.let { File(URI(it)) }
        }
    }
}
