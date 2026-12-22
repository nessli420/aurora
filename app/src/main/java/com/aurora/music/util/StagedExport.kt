package com.aurora.music.util

import java.io.File
import java.io.OutputStream

/** Text that waits in a file for the listener to pick a place: Android can end the app while the picker is open. */
internal class StagedExport(private val file: File) {
    fun write(text: String) = file.writeText(text)

    /** False when nothing is staged or [target] can't be written. */
    fun moveTo(target: () -> OutputStream?): Boolean = try {
        file.inputStream().use { from -> target()?.use { from.copyTo(it) } } != null
    } catch (_: Exception) {
        false
    } finally {
        discard()
    }

    fun discard() { file.delete() }
}
