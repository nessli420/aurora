package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt

internal class Tracks : AutoCloseable {
    private val directory: File = Files.createTempDirectory("aurora-engine").toFile()

    fun wav(name: String, rate: Int, bits: Int, frames: Int, float: Boolean = false, channels: Int = 2, sample: (Int, Int) -> Number): File =
        File(directory, "$name.wav").apply { writeBytes(wavBytes(rate, channels, bits, frames, float, sample)) }

    fun song(file: File, id: String = file.nameWithoutExtension, rgTrack: Float = 0f, rgAlbum: Float = 0f) =
        Song(id, id, "Artist", "Album", "", 0, streamUrl = file.toPath().toUri().toString(),
            replayGainTrack = rgTrack, replayGainAlbum = rgAlbum)

    override fun close() {
        directory.deleteRecursively()
    }
}

/** For tests that compare every sample: nothing is faded and no silence comes first. */
internal val ABRUPT = OutputTimes(rampMs = 0, settleMs = 0)

internal class EventLog(engine: PlaybackEngine) : AutoCloseable {
    val events = CopyOnWriteArrayList<EngineEvent>()
    // written down by the thread that says it, so whoever sees the state that follows finds it in here
    private val job: Job = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
        engine.events.collect { events += it }
    }

    inline fun <reified T : EngineEvent> all(): List<T> = events.filterIsInstance<T>()

    fun transitions() = all<EngineEvent.Transition>()

    fun await(timeoutMs: Long = 20_000, predicate: (List<EngineEvent>) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate(events)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for events: $events" }
            Thread.sleep(5)
        }
    }

    override fun close() = job.cancel()
}

internal fun PlaybackEngine.await(timeoutMs: Long = 20_000, predicate: (EngineState) -> Boolean): EngineState = runBlocking {
    try {
        withTimeout(timeoutMs) { state.first(predicate) }
    } catch (e: Exception) {
        throw AssertionError("Timed out waiting for engine state: ${state.value}", e)
    }
}

internal fun eventually(timeoutMs: Long = 15_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        check(System.currentTimeMillis() < deadline) { "Condition not met in $timeoutMs ms" }
        Thread.sleep(5)
    }
}

internal fun pcm24(value: Int) = value / 8_388_608.0f

internal fun heard(backend: FakeBackend): List<Float> =
    backend.opened.flatMap { output -> output.heardFloats().let { all -> List(all.size / 2) { all[it * 2] } } }

/** The milliseconds that [com.aurora.music.desktop.audio.decode.markedWav] put into what was heard. */
internal fun heardMs(backend: FakeBackend): List<Int> = heard(backend).map { (it * 32_768).roundToInt() }.filter { it != 0 }

/** Where the song did not simply go on; opening a stream again may repeat or lose a millisecond. */
internal fun jumps(heard: List<Int>): List<Pair<Int, Int>> = heard.zipWithNext().filter { (a, b) -> abs(b - a) > 2 }
