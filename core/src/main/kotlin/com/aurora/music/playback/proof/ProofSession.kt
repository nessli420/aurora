package com.aurora.music.playback.proof

import com.aurora.music.playback.loudness.LoudnessWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** what the player tells the check: a stream to look at, or why there is none. */
sealed interface ProofTarget

data class NoProof(val reason: ProofReason) : ProofTarget

/** one stream of an output. Another stream is another source, but songs are numbered across all of them. */
interface ProofSource : ProofTarget {
    val point: ProofPoint
    val rate: Int
    /** of the decoded samples. */
    val channels: Int
    /** all that can wait between the decoder and [point], the buffer of the output included. */
    val queuedFrames: Long

    /** called from the thread of the check. */
    fun song(number: Int): ProofSong

    /** starts both taps, not from an audio thread. Null if the stream is gone. */
    fun open(plan: ProofPlan): ProofTaps?
}

class ProofTaps(val reference: ProofReader, val output: ProofReader, private val stop: () -> Unit) {
    fun close() = stop()
}

/** runs the check as long as somebody looks, and keeps nothing running otherwise. */
class ProofSession(private val watch: LoudnessWatch, private val target: Flow<ProofTarget>, private val limitBytes: Long, private val context: CoroutineContext = Dispatchers.Default) {
    private val published = MutableStateFlow<ProofReport?>(null)
    private val checker = ProofChecker()
    private val again = AtomicBoolean()

    /** null while nobody looks. */
    val report: StateFlow<ProofReport?> = published.asStateFlow()

    suspend fun run(): Unit = withContext(context) {
        launch { watch.startsOver.collect { again.set(true) } }
        watch.watched.collectLatest { looked ->
            try {
                if (looked) target.collectLatest(::follow)
            } finally {
                published.value = null
            }
        }
    }

    private suspend fun follow(target: ProofTarget) {
        if (target !is ProofSource) {
            published.value = ProofReport(ProofState.UNAVAILABLE, (target as NoProof).reason)
            return
        }
        val plan = ProofPlan.of(target.rate, target.channels, target.queuedFrames, limitBytes)
        if (plan == null) {
            published.value = ProofReport(ProofState.UNAVAILABLE, ProofReason.BUFFER_TOO_LONG, target.point, target.rate)
            return
        }
        published.value = ProofReport(ProofState.WAITING, point = target.point, rate = target.rate)
        val taps = target.open(plan) ?: return
        try {
            checker.attach(taps.reference, taps.output, target.point, target.rate, target.channels, plan.windowFrames, target::song)
            var rounds = 0
            while (true) {
                val over = taps.output.closed
                if (again.getAndSet(false)) {
                    checker.startOver()
                    rounds = 0
                }
                checker.step()
                // the last records get the round they may wait for
                if (over) checker.step()
                val report = checker.report
                if (over || rounds++ % PUBLISH_ROUNDS == 0 || report.state != published.value?.state) published.value = report
                if (over) return
                delay(ROUND_MS)
            }
        } finally {
            checker.detach()
            taps.close()
        }
    }

    internal companion object {
        const val ROUND_MS = 40L
        // twice a second is enough to read
        const val PUBLISH_ROUNDS = 13
    }
}
