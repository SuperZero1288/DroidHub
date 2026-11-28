package dev.droidhub.app.ui

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser

/** Native file pickers. These block the UI thread as modal dialogs, which is the expected desktop behaviour. */
object FileDialogs {
    fun pickFile(title: String, extensions: List<String> = emptyList()): Path? {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        if (extensions.isNotEmpty()) {
            dialog.setFilenameFilter { _, name -> extensions.any { name.endsWith(".$it", ignoreCase = true) } }
        }
        dialog.isVisible = true
        val file = dialog.file ?: return null
        return File(dialog.directory, file).toPath()
    }

    fun saveFile(title: String, suggested: String): Path? {
        val dialog = FileDialog(null as Frame?, title, FileDialog.SAVE)
        dialog.file = suggested
        dialog.isVisible = true
        val file = dialog.file ?: return null
        return File(dialog.directory, file).toPath()
    }

    fun pickDirectory(title: String, start: Path? = null): Path? {
        val chooser = JFileChooser(start?.toFile()).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.toPath() else null
    }
}
