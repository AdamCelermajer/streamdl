package dev.streamdl.app.desktop

import com.sun.jna.Native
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
    Os.LINUX -> withContext(Dispatchers.Swing) {
        val dialog = JFileChooser(start)
        dialog.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        if (dialog.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) dialog.selectedFile else null
    }
}
