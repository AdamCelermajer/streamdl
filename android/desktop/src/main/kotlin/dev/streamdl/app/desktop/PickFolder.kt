package dev.streamdl.app.desktop

import com.sun.jna.Native
import dev.streamdl.app.desktop.linux.DBus
import dev.streamdl.app.desktop.linux.Portal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

/** The system's dialog for choosing a folder. Null: nothing was chosen. */
internal suspend fun pickFolder(owner: Frame?, start: File?): File? = when (Os.current) {
    Os.WINDOWS -> withContext(Dispatchers.IO) { Windows.pickFolder(owner?.let(Native::getComponentPointer), start) }
    Os.MAC -> withContext(Dispatchers.Swing) { Mac.pickFolder(owner, start) }
    Os.LINUX -> {
        val window = owner?.let(Native::getComponentID)
        val asked = withContext(Dispatchers.IO) { runCatching { Portal.pickFolder(DBus.session() ?: error("no bus"), window, start) } }
        if (asked.isSuccess) asked.getOrNull() else withContext(Dispatchers.Swing) { javaDialog(owner, start) }
    }
}

/** Where the desktop has none of its own. */
private fun javaDialog(owner: Frame?, start: File?): File? {
    val dialog = JFileChooser(start)
    dialog.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    return if (dialog.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) dialog.selectedFile else null
}
