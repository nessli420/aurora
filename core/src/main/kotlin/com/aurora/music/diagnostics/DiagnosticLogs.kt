package com.aurora.music.diagnostics

import com.aurora.music.util.FileLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class DiagnosticLog(
    /** The name to save it under. */
    val name: String,
    /** False for what the app always writes down by itself. */
    val recorded: Boolean,
    val at: Long,
    val bytes: Long,
    val events: Int,
    val problems: Int,
    val interrupted: Boolean = false,
)

/** The saved recordings and the app's own log, to read, hand out and delete. */
class DiagnosticLogs(private val dir: File, private val appLog: FileLog, private val hidden: suspend () -> List<String> = { emptyList() }) {

    /** The app's own log first, then the recordings from the newest. */
    suspend fun list(): List<DiagnosticLog> = withContext(Dispatchers.IO) {
        listOfNotNull(app()) + dir.listFiles { file -> file.isFile && file.name.startsWith(DiagnosticRecorder.PREFIX) && file.name.endsWith(DiagnosticRecorder.ENDING) }
            .orEmpty().map(::recorded).sortedByDescending { it.at }
    }

    /** Its lines as they are handed out. What was noted since an account was added is cleaned with that account in mind too. */
    suspend fun read(log: DiagnosticLog): List<String> = withContext(Dispatchers.IO) {
        val sources = if (log.recorded) listOf(File(dir, log.name)) else appLog.files
        val clean = PrivateText(hidden(), names = log.recorded)
        sources.flatMap { file -> file.useLines { lines -> lines.map { if (it.startsWith("    at ") || it.startsWith("\tat ")) it else clean.clean(it) }.toList() } }
    }

    suspend fun export(log: DiagnosticLog, out: OutputStream) {
        val lines = read(log)
        withContext(Dispatchers.IO) { out.bufferedWriter().use { writer -> lines.forEach { writer.write(it); writer.write("\n") } } }
    }

    suspend fun delete(log: DiagnosticLog) = withContext(Dispatchers.IO) {
        if (log.recorded) File(dir, log.name).delete() else appLog.clear()
    }

    private fun app(): DiagnosticLog? {
        val files = appLog.files.ifEmpty { return null }
        val levels = files.flatMap { file -> file.useLines { lines -> lines.mapNotNull { APP_LINE.find(it)?.groupValues?.get(1) }.toList() } }
        return DiagnosticLog("aurora-app-log.txt", false, files.last().lastModified(), files.sumOf { it.length() }, levels.size, levels.count { it != "D" })
    }

    private fun recorded(file: File): DiagnosticLog {
        var events = 0
        var problems = 0
        var interrupted = false
        var at = file.lastModified()
        file.forEachLine { line ->
            when {
                line.startsWith("# started: ") -> parse(line.removePrefix("# started: "))?.let { at = it }
                line.startsWith("# ended: ") -> interrupted = line.contains(DiagnosticEnd.INTERRUPTED.label)
                isEvent(line) -> { events++; if (isProblem(line)) problems++ }
            }
        }
        return DiagnosticLog(file.name, true, at, file.length(), events, problems, interrupted)
    }

    companion object {
        private val APP_LINE = Regex("""^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} ([DWE])/""")
        private val EVENT = Regex("""^\d\d:\d\d:\d\d\.\d{3} [IWE] """)
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        fun isEvent(line: String): Boolean = EVENT.containsMatchIn(line)

        fun isProblem(line: String): Boolean = level(line).let { it == 'W' || it == 'E' }

        fun isError(line: String): Boolean = level(line) == 'E'

        private fun level(line: String): Char? = if (isEvent(line)) line[13] else APP_LINE.find(line)?.groupValues?.get(1)?.first()

        /** Only the warnings and errors, each with the lines that belong to it. */
        fun problems(lines: List<String>): List<String> {
            var inside = false
            return lines.filter { line ->
                when {
                    line.startsWith("# ") -> inside = false
                    isProblem(line) -> inside = true
                    isEvent(line) || APP_LINE.containsMatchIn(line) -> inside = false
                }
                inside
            }
        }

        private fun parse(stamp: String): Long? =
            runCatching { LocalDateTime.parse(stamp.trim(), STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
    }
}
