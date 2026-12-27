package com.aurora.music.desktop.ui

import com.aurora.music.desktop.platform.HostPlatform
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser
import javax.swing.UIManager

object FilePickers {
    fun openFile(title: String, extensions: List<String> = emptyList()): File? =
        if (HostPlatform.isMac) macDialog(title) {
            if (extensions.isNotEmpty()) setFilenameFilter { _, name -> matches(name, extensions) }
        } else dialog(title, FileDialog.LOAD, extensions.joinToString(";") { "*.$it" }.ifEmpty { null }).files.firstOrNull()

    internal fun matches(name: String, extensions: List<String>) = extensions.any { name.endsWith(".$it", ignoreCase = true) }

    private fun macDialog(title: String, setUp: FileDialog.() -> Unit): File? =
        FileDialog(null as Frame?, title, FileDialog.LOAD).apply { setUp(); isVisible = true }.files.firstOrNull()

    fun openFiles(title: String): List<File> =
        FileDialog(null as Frame?, title, FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()

    fun saveFile(title: String, suggestedName: String): File? =
        saveTarget(suggestedName) { name, folder -> dialog(title, FileDialog.SAVE, name, folder).files.firstOrNull() }

    internal fun saveTarget(suggestedName: String, ask: (name: String, folder: String?) -> File?): File? {
        var name = suggestedName
        var folder: String? = null
        while (true) {
            val typed = ask(name, folder) ?: return null
            val complete = withEnding(typed, suggestedName)
            if (complete == typed || !complete.exists()) return complete
            // the system asked about replacing the name as typed, so it has to ask about the complete one too
            name = complete.name
            folder = complete.parent
        }
    }

    // the system hands back a name typed without its ending as it is, and windows then neither opens the file nor lists it in aurora's own dialogs
    internal fun withEnding(typed: File, suggestedName: String): File {
        val ending = suggestedName.substringAfterLast('.', "")
        val own = typed.extension.lowercase()
        if (ending.isEmpty() || own == ending.lowercase() || own in ENDINGS) return typed
        return File(typed.parentFile, "${typed.name}.$ending")
    }

    fun pickFolder(title: String, start: File? = null): File? {
        if (HostPlatform.isMac) return pickMacFolder(title, start)
        runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        val chooser = JFileChooser(start).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
    }

    // awt opens finder's own panel for folders only while this property is set, and other dialogs must not see it
    private fun pickMacFolder(title: String, start: File?): File? {
        System.setProperty(FOLDERS, "true")
        return try {
            macDialog(title) { if (start != null) directory = start.path }
        } finally {
            System.clearProperty(FOLDERS)
        }
    }

    private fun dialog(title: String, mode: Int, file: String?, folder: String? = null) =
        FileDialog(null as Frame?, title, mode).apply {
            if (folder != null) directory = folder
            if (file != null) this.file = file
            isVisible = true
        }

    private const val FOLDERS = "apple.awt.fileDialogForDirectories"

    // what aurora writes or reads, so one of these typed on purpose stays; the 2 of "vol. 2" is not an ending
    private val ENDINGS = setOf("zip", "json", "m3u", "m3u8", "csv", "tsv", "txt", "xspf", "wav", "flac", "png", "jpg", "jpeg")
}
