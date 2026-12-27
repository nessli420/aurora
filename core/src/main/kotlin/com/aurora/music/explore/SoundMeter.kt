package com.aurora.music.explore

import com.aurora.music.data.SonicFeatures
import com.aurora.music.mix.TempoMeter
import com.aurora.music.model.Song
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

// how a stretch of a song sounds; energy and vocals from 1 to 100, no vocals without lyrics to go by, no bpm without a steady beat
class SoundTraits(val energy: Int, val vocals: Int?, val bpm: Int?, val print: FloatArray)

// listens to the part of a song its preview plays
interface SongEar {
    // [asked] when the listener wants a certain sound, which is worth more data than only showing it
    fun open(asked: Boolean): Boolean
    suspend fun hear(song: Song): SoundTraits?
}

// measures one stretch of decoded sound as it comes in
class SoundMeter(sampleRate: Int, private val channels: Int) {
    class Measured(val level: Double, val bpm: Int?, val print: FloatArray)

    private val factor = (sampleRate / RATE.toDouble()).roundToInt().coerceAtLeast(1)
    private val rate = sampleRate / factor
    private val mono = FloatArray(rate * SECONDS)
    private val slice = max(1, rate / SLICES)
    private val loudness = ArrayList<Float>()
    private var filled = 0
    private var sum = 0f
    private var held = 0
    private var sliceSquare = 0.0
    private var sliceSize = 0

    val full: Boolean get() = filled >= mono.size

    fun feed(pcm: ShortArray, length: Int) {
        if (full) return
        var i = 0
        while (i + channels <= length && !full) {
            var frame = 0f
            for (c in 0 until channels) frame += pcm[i + c] / 32768f
            i += channels
            sum += frame / channels
            if (++held < factor) continue
            val value = sum / factor
            sum = 0f
            held = 0
            mono[filled++] = value
            sliceSquare += value * value
            if (++sliceSize == slice) {
                loudness += sqrt(sliceSquare / slice).toFloat()
                sliceSquare = 0.0
                sliceSize = 0
            }
        }
    }

    // null for less than ten seconds or for silence
    fun measure(): Measured? {
        if (filled < rate * LEAST) return null
        val level = sqrt(loudness.sumOf { it.toDouble() * it } / loudness.size)
        if (level < SILENCE) return null
        val print = SonicFeatures.analyzeSamples(mono, filled, rate) ?: return null
        val tempo = TempoMeter.measure(loudness, slice.toDouble() / rate)
        if (tempo.bpm > 0) print[print.lastIndex] = ((tempo.bpm - 60) / 120).coerceIn(0f, 1f)
        return Measured(level, tempo.bpm.roundToInt().takeIf { it > 0 }, print)
    }

    companion object {
        const val SECONDS = 24
        private const val LEAST = 10
        private const val RATE = 22_050
        private const val SLICES = 50
        private const val SILENCE = 1e-4
    }
}
