package com.aurora.music.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class DiagnosticPhase { IDLE, RECORDING, STOPPED }

data class DiagnosticState(
    val phase: DiagnosticPhase = DiagnosticPhase.IDLE,
    val startedAt: Long = 0,
    val stoppedAt: Long = 0,
    val counts: DiagnosticCounts = DiagnosticCounts(),
    val end: DiagnosticEnd? = null,
    /** The last start or save did not work, for want of space mostly. */
    val failed: Boolean = false,
)

/** Watches one part of the app for as long as a recording runs. */
class DiagnosticProbe(val area: DiagnosticArea, val run: suspend () -> Unit)

/**
 * Runs, stops and saves recordings. One that is not saved yet lies beside the saved ones as a draft, so a recording
 * that Aurora did not survive is still there the next time.
 */
class DiagnosticRecorder(
    private val dir: File,
    private val scope: CoroutineScope,
    /** What to know about the device and the setup, one line each. */
    private val facts: suspend () -> List<String> = { emptyList() },
    /** Values that must never be in a recording, like the accounts' names and servers. */
    private val hidden: suspend () -> List<String> = { emptyList() },
    private val probes: () -> List<DiagnosticProbe> = { emptyList() },
    private val maxBytes: Long = MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var recording: DiagnosticRecording? = null
    private var watching: Job? = null
    private val _state = MutableStateFlow(DiagnosticState())
    val state: StateFlow<DiagnosticState> = _state.asStateFlow()
    private val draft get() = File(dir, "recording$DRAFT")

    /** Keeps what an earlier run of the app left behind. */
    suspend fun recover() = lock.withLock {
        withContext(Dispatchers.IO) { if (recording == null && _state.value.phase == DiagnosticPhase.IDLE && draft.isFile) keepInterrupted() }
    }

    suspend fun start(areas: Set<DiagnosticArea>, names: Boolean): Boolean = lock.withLock {
        if (_state.value.phase != DiagnosticPhase.IDLE || areas.isEmpty()) return@withLock false
        withContext(Dispatchers.IO) {
            val now = clock()
            try {
                dir.mkdirs()
                if (draft.isFile) keepInterrupted()
                val begun = DiagnosticRecording(draft, areas, names, quietly(emptyList(), hidden), maxBytes, clock,
                    onWritten = { counts -> _state.update { if (it.phase == DiagnosticPhase.RECORDING) it.copy(counts = counts) else it } },
                    onEnd = { why -> scope.launch { stop(why) } })
                begun.head(listOf(TITLE, "started: ${DiagnosticRecording.stamp(now)}", "records: ${areas.sorted().joinToString { it.label }}",
                    "song names: ${if (names) "yes" else "no"}") + quietly(listOf("the device could not be described"), facts))
                recording = begun
                _state.value = DiagnosticState(DiagnosticPhase.RECORDING, startedAt = now)
                Diagnostics.recording = begun
                watching = scope.launch {
                    probes().filter { it.area in areas }.forEach { probe ->
                        launch {
                            try { probe.run() } catch (e: CancellationException) { throw e }
                            // a watcher that breaks must not take the app or the recording with it
                            catch (e: Throwable) { Diagnostics.write(probe.area, DiagnosticLevel.WARN, "stopped watching", e) }
                        }
                    }
                }
                true
            } catch (_: java.io.IOException) {
                draft.delete()
                _state.value = DiagnosticState(failed = true)
                false
            }
        }
    }

    suspend fun stop() = stop(DiagnosticEnd.STOPPED)

    private suspend fun stop(how: DiagnosticEnd): Unit = lock.withLock {
        val running = recording ?: return@withLock
        watching?.cancel()
        watching = null
        Diagnostics.recording = null
        withContext(Dispatchers.IO) { running.finish(how) }
        recording = null
        _state.update { it.copy(phase = DiagnosticPhase.STOPPED, stoppedAt = clock(), end = how) }
    }

    /** A line of its own at the moment somebody sees the problem. */
    fun mark() { recording?.write(DiagnosticArea.ACTIONS, DiagnosticLevel.WARN, MARK, null) }

    /** Puts a stopped recording with the saved ones and tells under which name, null if that did not work. */
    suspend fun save(): String? = lock.withLock {
        if (_state.value.phase != DiagnosticPhase.STOPPED) return@withLock null
        withContext(Dispatchers.IO) {
            val saved = free(_state.value.startedAt)
            if (draft.renameTo(saved)) { _state.value = DiagnosticState(); saved.name }
            else { _state.update { it.copy(failed = true) }; null }
        }
    }

    suspend fun discard() = lock.withLock {
        if (_state.value.phase != DiagnosticPhase.STOPPED) return@withLock
        withContext(Dispatchers.IO) { draft.delete() }
        _state.value = DiagnosticState()
    }

    private fun keepInterrupted() {
        val at = draft.lastModified()
        val ended = draft.useLines { lines -> lines.any { it.startsWith("# ended: ") } }
        if (!ended) runCatching { draft.appendText("\n" + DiagnosticRecording.footer(at, DiagnosticEnd.INTERRUPTED) + "\n") }
        draft.renameTo(free(at))
    }

    private fun free(at: Long): File {
        val name = PREFIX + LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()).format(NAME)
        return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$name$ENDING" else "$name-$it$ENDING") }.first { !it.exists() }
    }

    // a class the packaged app lacks is an error and no exception
    private suspend fun <T> quietly(otherwise: T, read: suspend () -> T): T =
        try { read() } catch (e: CancellationException) { throw e } catch (_: Throwable) { otherwise }

    companion object {
        const val MAX_BYTES = 10L * 1024 * 1024
        const val TITLE = "Aurora diagnostic"
        const val MARK = "---------- marked by hand: the problem is here ----------"
        internal const val PREFIX = "aurora-diagnostic-"
        internal const val ENDING = ".txt"
        private const val DRAFT = ".part"
        private val NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")
    }
}
