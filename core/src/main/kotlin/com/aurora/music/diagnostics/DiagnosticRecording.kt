package com.aurora.music.diagnostics

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

data class DiagnosticCounts(val events: Int = 0, val warnings: Int = 0, val errors: Int = 0, val recent: List<String> = emptyList())

/** One recording on its way to [file]. Anybody may write from any thread; a thread of its own cleans the lines and saves them. */
internal class DiagnosticRecording(
    val file: File,
    val areas: Set<DiagnosticArea>,
    val names: Boolean,
    hidden: Collection<String>,
    private val maxBytes: Long,
    private val clock: () -> Long,
    private val onWritten: (DiagnosticCounts) -> Unit,
    /** Called once when it cannot go on by itself, with why. */
    private val onEnd: (DiagnosticEnd) -> Unit,
) : Closeable {
    private class Line(val at: Long, val area: DiagnosticArea, val level: DiagnosticLevel, val message: String, val error: Throwable?)

    private val private = PrivateText(hidden, names)
    private val waiting = LinkedBlockingQueue<Line>(MAX_WAITING)
    private val lost = AtomicInteger()
    private val songs = ConcurrentHashMap<String, Int>()
    private val out = file.bufferedWriter()
    private var bytes = 0L
    private var counts = DiagnosticCounts()
    private var ended = false
    @Volatile private var closed = false
    private val writer = thread(isDaemon = true, name = "diagnostics") {
        while (!closed) {
            try { Thread.sleep(WRITE_EVERY_MS) } catch (_: InterruptedException) { }
            flush()
        }
    }

    fun numberOf(song: String): Int = songs[song] ?: synchronized(songs) { songs.getOrPut(song) { songs.size + 1 } }

    fun write(area: DiagnosticArea, level: DiagnosticLevel, message: String, error: Throwable?) {
        if (!closed && !waiting.offer(Line(clock(), area, level, message, error))) lost.incrementAndGet()
    }

    /** Facts about the recording itself, which stand apart from what happened. */
    @Synchronized fun head(lines: List<String>) = attempt {
        lines.forEach { put("# " + private.clean(it).replace('\n', ' ')) }
        out.flush()
    }

    @Synchronized fun flush() {
        if (ended) return
        val batch = ArrayList<Line>().also { waiting.drainTo(it) }
        val missed = lost.getAndSet(0)
        if (batch.isEmpty() && missed == 0) return
        val shown = ArrayList<String>(batch.size)
        var warnings = 0
        var errors = 0
        attempt {
            for (line in batch) {
                val text = "${time(line.at)} ${line.level.letter} ${line.area.label}: " + private.clean(line.message).replace("\n", "\n    ")
                put(text)
                line.error?.let { put(trace(it)) }
                if (line.level == DiagnosticLevel.WARN) warnings++
                if (line.level == DiagnosticLevel.ERROR) errors++
                shown += text
            }
            if (missed > 0) put("${time(clock())} W app: $missed events came too fast to be written")
            out.flush()
        }
        counts = DiagnosticCounts(counts.events + batch.size, counts.warnings + warnings, counts.errors + errors, (counts.recent + shown).takeLast(RECENT))
        onWritten(counts)
        if (!ended && bytes > maxBytes) end(DiagnosticEnd.FULL)
    }

    /** Ends the file with [how]. Nothing is written after it. */
    @Synchronized fun finish(how: DiagnosticEnd) {
        flush()
        if (!closed) runCatching { put(footer(clock(), how)) }
        close()
    }

    @Synchronized override fun close() {
        closed = true
        ended = true
        runCatching { out.close() }
        if (Thread.currentThread() !== writer) writer.interrupt()
    }

    private fun end(why: DiagnosticEnd) { ended = true; onEnd(why) }

    private inline fun attempt(block: () -> Unit) {
        try { block() } catch (_: IOException) { if (!ended) end(DiagnosticEnd.STORAGE) }
    }

    private fun put(text: String) {
        out.write(text)
        out.write("\n")
        bytes += text.length + 1
    }

    // the message can name a file or a server, the frames cannot
    private fun trace(error: Throwable): String = error.stackTraceToString().trimEnd().lines().take(MAX_TRACE)
        .joinToString("\n") { "    " + if (it.trimStart().startsWith("at ")) it.trim() else private.clean(it.trim()) }

    companion object {
        private const val MAX_WAITING = 20_000
        private const val WRITE_EVERY_MS = 250L
        private const val MAX_TRACE = 60
        private const val RECENT = 60
        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        private fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())
        fun time(at: Long): String = local(at).format(TIME)
        fun stamp(at: Long): String = local(at).format(STAMP)
        fun footer(at: Long, how: DiagnosticEnd) = "# ended: ${stamp(at)} (${how.label})"
    }
}

enum class DiagnosticEnd(val label: String) {
    STOPPED("stopped"), FULL("reached its largest size"), STORAGE("could not be written any further"), INTERRUPTED("Aurora closed while it ran")
}
