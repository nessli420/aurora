package com.aurora.music.playback.compare

import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetAssets
import com.aurora.music.data.ProcessingPresetBundle
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.appliedAudio
import com.aurora.music.data.requiresImpulseResponse
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.activeFor
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.measure.ChainRender
import com.aurora.music.playback.measure.ChainStalled
import com.aurora.music.playback.measure.ListeningVolume
import com.aurora.music.playback.measure.SoundNow
import com.aurora.music.playback.measure.bypassesSettings
import com.aurora.music.playback.measure.soundNow
import com.aurora.music.playback.measure.systemEffects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** What the listener picks for one side. */
sealed interface ComparisonChoice {
    data object Original : ComparisonChoice
    data object Now : ComparisonChoice
    data class Saved(val preset: ProcessingPreset) : ComparisonChoice
}

/** One side with all that shapes its sound. Without any arguments it is the song as it was decoded. */
class ComparisonSide(val sound: DspChainSettings = DspChainSettings(), private val policy: OutputRatePolicy? = null, val reverb: ReverbPrefs = ReverbPrefs(),
    val impulse: ImpulseResponse? = null, val impulses: Map<String, ImpulseResponse> = emptyMap()) {
    /** equal for sides with the same settings, the loudness of songs is left out of a comparison. */
    val key: Any = listOf(sound.copy(audio = sound.audio.copy(replayGain = 0), level = GainPolicy()), policy?.resampler, reverb)
    /** a stage goes by the volume, which is fixed once the side is rendered. */
    val followsVolume: Boolean get() = sound.rack.activeFor(sound.audio.dspMode)?.nodes.orEmpty().any { it.kind == RackNodeKind.LOUDNESS && !it.bypass && it.wet > 0f }

    /** the original is converted like the side it is compared with. */
    fun policy(other: ComparisonSide): OutputRatePolicy = policy ?: other.policy ?: OutputRatePolicy()
}

/** [bypassed] is a song that goes to the output without any of these settings. */
class ComparisonSides(val a: ComparisonSide, val b: ComparisonSide, val bypassed: Boolean = false) {
    val followVolume: Boolean get() = a.followsVolume || b.followsVolume
}

/** Reads both sides at once, [path] is what the song goes through, read while the player still plays. With [systemEffects] the effects of android count, which no render can play. */
suspend fun SettingsStore.comparisonSides(a: ComparisonChoice, b: ComparisonChoice, path: SignalPath, systemEffects: Boolean = false): ComparisonSides {
    val now = soundNow()
    val bypassed = now.bypassed || path.bypassesSettings
    suspend fun side(choice: ComparisonChoice): ComparisonSide = when (choice) {
        ComparisonChoice.Original -> ComparisonSide()
        ComparisonChoice.Now -> {
            expect(!bypassed, ComparisonProblem.BYPASSED)
            val rack = now.sound.rack.activeFor(now.sound.audio.dspMode)
            expect(rack != null || !now.sound.audio.dspConvEnabled || now.sound.audio.dspConvIrPath.isBlank() || now.impulse != null, ComparisonProblem.IMPULSE)
            ComparisonSide(now.sound, now.policy, now.reverb, now.impulse, now.impulses)
        }
        is ComparisonChoice.Saved -> withContext(Dispatchers.IO) { side(choice.preset, now) }
    }
    return ComparisonSides(side(a), side(b), bypassed).also {
        expect(!systemEffects || !it.a.sound.audio.systemEffects && !it.b.sound.audio.systemEffects, ComparisonProblem.SYSTEM_EFFECTS)
    }
}

// what applying the preset gives: it holds no reverb and no correction, so those of now stay
private fun side(preset: ProcessingPreset, now: SoundNow): ComparisonSide = try {
    val impulse = if (preset.requiresImpulseResponse()) {
        val file = File(preset.audio.dspConvIrPath)
        expect(file.isFile && ProcessingPresetBundle.sha256(file) == preset.irSha256, ComparisonProblem.IMPULSE)
        ImpulseResponse.loadWavResult(file).getOrThrow()
    } else null
    ProcessingPresetAssets.validateFiles(preset.rackImpulseAssets)
    val impulses = preset.rackImpulseAssets.associate { it.id to ImpulseResponse.loadWavResult(File(it.prepared?.path ?: it.sourcePath)).getOrThrow() }
    val room = now.reverb.concertPrefs.roomImpulse?.let { id -> now.impulses[id]?.let { id to it } }
    ComparisonSide(DspChainSettings(preset.appliedAudio, preset.playback.monoAudio, preset.rack, correction = now.sound.correction),
        preset.playback.outputRatePolicy, now.reverb, impulse, impulses + listOfNotNull(room))
} catch (failure: Exception) {
    throw failure as? ComparisonException ?: ComparisonException(ComparisonProblem.IMPULSE, failure)
}

/** Decoded stereo, with [warmupFrames] in front of the selection that settle the effects. */
class ComparisonSource(val rate: Int, val samples: DoubleArray, val warmupFrames: Int)

object ComparisonLength {
    const val WARMUP_SECONDS = 2
    private const val MOST_SECONDS = 15
    private const val LEAST_SECONDS = 4
    private const val MOST_FRAMES = 1_000_000

    /** how many frames to decode, so that neither the song nor its renders take too much memory. */
    fun frames(sourceRate: Int, outputRate: Int, warmupSeconds: Int): Int {
        fun room(rate: Int) = maxOf(MOST_FRAMES.toDouble() / rate, (WARMUP_SECONDS + LEAST_SECONDS).toDouble())
        return (minOf(warmupSeconds + MOST_SECONDS.toDouble(), room(sourceRate), room(outputRate)) * sourceRate).toInt()
    }
}

/** Plays both sides through the chain of the players, effects at the rate of the song and then the conversion. */
object ComparisonRender {
    suspend fun prepare(source: ComparisonSource, outputRate: Int, a: ComparisonSide, b: ComparisonSide, volume: ListeningVolume = ListeningVolume(),
        onProgress: (Float) -> Unit = {}): ComparisonAudio = withContext(Dispatchers.Default) {
        expect(outputRate in 8_000..768_000, ComparisonProblem.OUTPUT)
        val first = render(source, outputRate, a, a.policy(b), volume) { onProgress(it / 2) }
        val second = render(source, outputRate, b, b.policy(a), volume) { onProgress(.5f + it / 2) }
        // the chain has already left out what it looks ahead, so nothing is cut for a delay
        ComparisonMatching.match(outputRate, first, second, warmupFrames = (source.warmupFrames.toLong() * outputRate / source.rate).toInt())
    }

    /** as long as the source, without what rings on after it. */
    suspend fun render(source: ComparisonSource, outputRate: Int, side: ComparisonSide, policy: OutputRatePolicy = side.policy(side),
        volume: ListeningVolume = ListeningVolume(), onProgress: (Float) -> Unit = {}): DoubleArray {
        val context = currentCoroutineContext()
        val frames = source.samples.size / 2
        var told = -1
        lateinit var chain: ChainRender
        chain = ChainRender(side.sound, source.rate, outputRate, side.impulse, policy, prepare = {
            reverbSettings = side.reverb
            setRackImpulses(side.impulses)
            relativeVolume = volume.gain; volumeFraction = volume.fraction; fullScaleDb = volume.fullScaleDb
        }, alive = {
            context.ensureActive()
            val share = (chain.position * 100L / frames).toInt()
            if (share != told) { told = share; onProgress(share / 100f) }
        })
        try { chain.open() } catch (failure: IllegalStateException) {
            when (failure) {
                is CancellationException -> throw failure
                is ChainStalled -> throw ComparisonException(ComparisonProblem.SLOW, failure)
                else -> throw ComparisonException(if (side.impulse != null || side.impulses.isNotEmpty()) ComparisonProblem.IMPULSE else ComparisonProblem.SETTINGS, failure)
            }
        }
        expect(!chain.measuredRoomMissing, ComparisonProblem.IMPULSE)
        val result = try { chain.render(source.samples, tail = false) } catch (failure: ChainStalled) { throw ComparisonException(ComparisonProblem.SLOW, failure) }
        expect(chain.report?.convolutionUnavailableReason == null, ComparisonProblem.IMPULSE)
        if (told < 100) onProgress(1f)
        return result
    }
}

/** Lets [block] take as long as it needs while it says that it moves, and ends it after [limitMs] without a word. */
suspend fun <T> whileItMoves(limitMs: Long = 90_000, block: suspend (moved: () -> Unit) -> T): T = coroutineScope {
    val last = AtomicLong(System.nanoTime())
    val work = async { block { last.set(System.nanoTime()) } }
    var stalled = false
    val watch = launch {
        while (true) {
            val left = limitMs - (System.nanoTime() - last.get()) / 1_000_000
            if (left <= 0) break
            delay(left)
        }
        stalled = true
        work.cancel()
    }
    try { work.await() } catch (cancelled: CancellationException) {
        if (stalled) throw ComparisonException(ComparisonProblem.SLOW) else throw cancelled
    } finally { watch.cancel() }
}

/** How often the same two sides were tested on the same part of a song since the app started, whichever was A. */
class ComparisonRuns {
    private data class Tested(val sides: Set<Any>, val song: String, val startSeconds: Int)
    private val finished = HashMap<Any, Int>()

    /** [song] stays the same when the song gets another address. */
    fun pair(sides: ComparisonSides, song: String, startSeconds: Int): Any = Tested(setOf(sides.a.key, sides.b.key), song, startSeconds)
    fun finish(pair: Any): Int = (finished.getOrDefault(pair, 0) + 1).also { finished[pair] = it }
}

/** What the page of a comparison shows. */
data class ComparisonUiState(val preparing: Boolean = false, val progress: Float = 0f, val active: Boolean = false,
    val blind: Boolean = false, val selection: ComparisonSelection = ComparisonSelection.A,
    val answered: Int = 0, val planned: Int = AbxTrial.TRIALS, val result: AbxResult? = null,
    val levels: ComparisonLevels? = null, val rate: Int = 0, val selectionFrames: Int = 0, val problem: ComparisonProblem? = null,
    /** what A and B are, also after the listener has chosen something else. */
    val a: ComparisonChoice = ComparisonChoice.Original, val b: ComparisonChoice = ComparisonChoice.Now,
    val same: Boolean = false, val bypassed: Boolean = false,
    /** how many tests of this pair were finished, this one included. */
    val runs: Int = 0)
