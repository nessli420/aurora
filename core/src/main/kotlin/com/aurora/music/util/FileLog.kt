package com.aurora.music.util

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What the app says about itself, kept on disk so a problem can be looked up afterwards. */
class FileLog(private val dir: File, private val maxBytes: Long = 2L * 1024 * 1024, private val keep: Int = 3, private val echo: Boolean = true) {
    private val file = File(dir, "aurora.log")
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    /** The oldest first. */
    val files: List<File> get() = ((keep downTo 1).map { File(dir, "aurora.$it.log") } + file).filter { it.isFile }

    fun write(level: AppLog.Level, tag: String, message: String, error: Throwable?) {
        val entry = "${LocalDateTime.now().format(stamp)} ${level.name.first()}/$tag: $message\n" + error?.stackTraceToString().orEmpty()
        if (echo) System.err.print(entry)
        synchronized(this) {
            runCatching {
                dir.mkdirs()
                if (file.length() > 0 && file.length() + entry.length > maxBytes) rotate()
                file.appendText(entry)
            }
        }
    }

    fun clear() = synchronized(this) { files.forEach { it.delete() } }

    private fun rotate() {
        for (index in keep - 1 downTo 1) {
            val older = File(dir, "aurora.$index.log")
            if (older.isFile) Files.move(older.toPath(), File(dir, "aurora.${index + 1}.log").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        Files.move(file.toPath(), File(dir, "aurora.1.log").toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
