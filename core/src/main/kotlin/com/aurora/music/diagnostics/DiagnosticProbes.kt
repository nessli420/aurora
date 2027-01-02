package com.aurora.music.diagnostics

import com.aurora.music.data.PcmLevels
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.log10

/** The probes both apps share. */
object DiagnosticProbes {

    /** The settings as they are, then each one that changes. */
    fun settings(settings: Flow<Map<String, String>>) = DiagnosticProbe(DiagnosticArea.ACTIONS) {
        var before: Map<String, String>? = null
        settings.distinctUntilChanged().collect { now ->
            val old = before
            before = now
            if (old == null) Diagnostics.action { "settings: " + now.toSortedMap().entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "nothing changed from the start" } }
            else (old.keys + now.keys).sorted().filter { old[it] != now[it] }.forEach { key ->
                Diagnostics.action { "setting $key: ${old[key] ?: "not set"} to ${now[key] ?: "not set"}" }
            }
        }
    }

    /** Something that is one of a few values, noted whenever it is another one. */
    fun <T> changes(area: DiagnosticArea, values: Flow<T>, text: (T) -> String?) = DiagnosticProbe(area) {
        var before: String? = null
        values.collect { value ->
            val now = text(value) ?: return@collect
            if (now != before) Diagnostics.note(area) { now }
            before = now
        }
    }

    fun memory(more: () -> String = { "" }) = DiagnosticProbe(DiagnosticArea.APP) {
        val runtime = Runtime.getRuntime()
        while (true) {
            Diagnostics.note(DiagnosticArea.APP) {
                "memory ${mb(runtime.totalMemory() - runtime.freeMemory())} of ${mb(runtime.maxMemory())}, ${Thread.activeCount()} threads" +
                    more().let { if (it.isEmpty()) "" else ", $it" }
            }
            delay(30_000)
        }
    }

    /** Tells when the thread that draws did nothing for a while, and what kept it. [post] runs something on that thread. */
    fun freezes(thread: () -> Thread?, afterMs: Long = 700, post: (() -> Unit) -> Unit) = DiagnosticProbe(DiagnosticArea.APP) {
        // on a thread pool, since a blocked main thread must not hold up what watches it
        withContext(Dispatchers.IO) {
            while (true) {
                val answered = CompletableDeferred<Unit>()
                val asked = System.nanoTime()
                post { answered.complete(Unit) }
                if (withTimeoutOrNull(afterMs) { answered.await() } == null) {
                    val stack = thread()?.stackTrace.orEmpty().take(30).joinToString("\n") { "at $it" }
                    answered.await()
                    Diagnostics.note(DiagnosticArea.APP, DiagnosticLevel.WARN) { "the screen froze for ${(System.nanoTime() - asked) / 1_000_000} ms, busy with\n$stack" }
                }
                delay(300)
            }
        }
    }

    /** What happens to the sound on its way out: each change of it, and how loud it is every ten seconds. */
    fun signalPath(read: () -> SignalPath) = DiagnosticProbe(DiagnosticArea.AUDIO) {
        var before: List<String> = emptyList()
        var underruns = 0L
        var usbErrors = 0L
        var second = 0
        while (true) {
            val path = read()
            val now = describe(path)
            val changed = now.filter { it !in before }
            if (changed.isNotEmpty()) Diagnostics.note(DiagnosticArea.AUDIO) { "signal path: " + changed.joinToString("; ") }
            before = now
            val dry = path.audioTrackUnderruns ?: path.dropouts ?: 0
            if (dry > underruns) Diagnostics.note(DiagnosticArea.AUDIO, DiagnosticLevel.WARN) { "the output ran dry ${dry - underruns} times" }
            underruns = dry
            val usb = path.usbDiagnostics?.let { it.packetErrors + it.timeouts } ?: 0
            if (usb > usbErrors) Diagnostics.note(DiagnosticArea.AUDIO, DiagnosticLevel.WARN) { "usb: ${usb - usbErrors} more packet errors or timeouts" }
            usbErrors = usb
            if (second++ % 10 == 0) path.measurements?.takeIf { path.active }?.let { measured ->
                Diagnostics.note(DiagnosticArea.AUDIO) { "level before processing ${level(measured.before)}, after ${level(measured.after)}" }
            }
            delay(1_000)
        }
    }

    internal fun describe(path: SignalPath): List<String> {
        // a receiver or a dac carries the name somebody gave it
        val device = path.output.substringAfter(" · ", "")
        fun shown(text: String) = if (device.length < 3) text else text.replace(device, AppLog.name(device))
        fun stage(stage: SignalStage) = "${stage.title.lowercase()}: ${shown(stage.detail)}" + stage.format?.let { " (${it.describe()})" }.orEmpty()
        if (!path.active) return listOf("not active, ${shown(path.output.ifBlank { "no output" })}", shown(path.note))
        return listOf("output: ${shown(path.output)}", "samples ${path.preservation.name.lowercase()}: ${path.reasons.joinToString(", ") { shown(it) }}") +
            listOf(path.source, path.decoder, path.processing, path.resampling, path.outputStage).map(::stage)
    }

    private fun level(level: PcmLevels?): String {
        if (level == null) return "unknown"
        val peak = maxOf(level.leftPeak.toDouble(), level.rightPeak.toDouble())
        return if (peak <= 0.0) "silent" else String.format(Locale.ROOT, "%.1f dB", 20 * log10(peak))
    }

    fun mb(bytes: Long): String = "${bytes / (1024 * 1024)} MB"
}

/** Notices music that should sound but does not move on. Asked about once a second. */
class StuckPlayback(private val afterMs: Long = 4_000) {
    private var position = Long.MIN_VALUE
    private var since = 0L
    private var told = false

    fun sample(playing: Boolean, positionMs: Long, now: Long) {
        if (!Diagnostics.records(DiagnosticArea.PLAYBACK) || !playing || positionMs != position) {
            if (told && playing) Diagnostics.note(DiagnosticArea.PLAYBACK) { "playback moves again after ${now - since} ms" }
            position = if (playing) positionMs else Long.MIN_VALUE
            since = now
            told = false
        } else if (!told && now - since >= afterMs) {
            told = true
            Diagnostics.note(DiagnosticArea.PLAYBACK, DiagnosticLevel.WARN) { "should play but stands still at $positionMs ms for ${now - since} ms" }
        }
    }
}
