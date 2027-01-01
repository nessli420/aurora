package com.aurora.music.playback.engine

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** folds surround into stereo by ITU-R BS.775, lowered by what unrelated channels add up to. a [FoldLimiter] holds the rare peaks above full scale. */
class StereoDownmix private constructor(val channels: Int, speakers: List<Int>, places: IntArray) {
    private val left = DoubleArray(channels)
    private val right = DoubleArray(channels)
    /** what the front channels lose, zero or below. */
    val gainDb: Double
    /** how far the highest peak of a single channel can rise when all of them line up, one or more. */
    val rise: Double
    /** the layout has a bass channel, which is left out. */
    val leavesBassOut = speakers.any { it in BASS }
    /** the standard only goes up to five channels and a bass channel. */
    val extended = speakers.any { it !in STANDARD } || listOf(SIDE_LEFT, SIDE_RIGHT).any { it in speakers } && listOf(BACK_LEFT, BACK_RIGHT).any { it in speakers }

    /** [count] channels without named speakers, in the order of a wav file, or by [order], which names the input channel of each place. */
    constructor(count: Int, order: IntArray? = null) : this(count, speakersOf(order?.size ?: count), order ?: IntArray(max(count, 0)) { it })

    init {
        require(channels > 0 && places.isNotEmpty() && places.all { it in 0 until channels })
        for (i in places.indices) {
            val side = SIDES.getValue(speakers[i])
            left[places[i]] += side.first
            right[places[i]] += side.second
        }
        val scale = 1 / max(1.0, sqrt(max(left.sumOf { it * it }, right.sumOf { it * it })))
        for (i in 0 until channels) { left[i] *= scale; right[i] *= scale }
        gainDb = 20 * log10(scale)
        rise = max(1.0, max(left.sum(), right.sum()))
    }

    /** what each channel gives to the left and then to the right. */
    fun matrix(): DoubleArray = left + right

    fun process(input: DoubleArray, firstFrame: Int, frames: Int, output: DoubleArray) {
        var at = firstFrame * channels
        for (i in 0 until frames) {
            var l = 0.0
            var r = 0.0
            for (c in 0 until channels) { val v = input[at++]; l += v * left[c]; r += v * right[c] }
            output[i * 2] = l
            output[i * 2 + 1] = r
        }
    }

    companion object {
        private const val HALF_POWER = 0.7071067811865476
        // the bits of a wav file's and ffmpeg's channel masks
        private const val BACK_LEFT = 4
        private const val BACK_RIGHT = 5
        private const val SIDE_LEFT = 9
        private const val SIDE_RIGHT = 10
        private const val MONO = -1
        private val BASS = setOf(3, 35)
        private val STANDARD = setOf(MONO, 0, 1, 2, 3, BACK_LEFT, BACK_RIGHT, SIDE_LEFT, SIDE_RIGHT)
        private val SIDES: Map<Int, Pair<Double, Double>> = buildMap {
            put(MONO, 1.0 to 1.0)
            put(0, 1.0 to 0.0)
            put(1, 0.0 to 1.0)
            put(2, HALF_POWER to HALF_POWER)
            for (bass in BASS) put(bass, 0.0 to 0.0)
            for (place in listOf(BACK_LEFT, 6, SIDE_LEFT, 12, 15, 31, 33, 36)) put(place, HALF_POWER to 0.0)
            for (place in listOf(BACK_RIGHT, 7, SIDE_RIGHT, 14, 17, 32, 34, 37)) put(place, 0.0 to HALF_POWER)
            for (place in listOf(8, 11, 13, 16)) put(place, 0.5 to 0.5)
        }
        // what a count alone stands for in wav and flac files and on android
        private val LAYOUTS = mapOf(2 to 0x3L, 3 to 0x7L, 4 to 0x33L, 5 to 0x37L, 6 to 0x3FL, 7 to 0x70FL, 8 to 0x63FL, 10 to 0x2D03FL, 12 to 0x2D63FL)

        private fun places(mask: Long) = (0 until 64).filter { mask ushr it and 1L != 0L }

        // a layout nobody named alternates between left and right
        private fun speakersOf(count: Int): List<Int> = if (count == 1) listOf(MONO)
            else LAYOUTS[count]?.let(::places) ?: List(max(count, 0)) { if (it % 2 == 0) SIDE_LEFT else SIDE_RIGHT }

        /** for the channels of [mask] in its order, or null when it has a place without a known side. */
        fun ofMask(mask: Long): StereoDownmix? {
            val speakers = places(mask)
            if (speakers.isEmpty() || speakers.any { it !in SIDES }) return null
            return StereoDownmix(speakers.size, speakers, IntArray(speakers.size) { it })
        }

        fun describe(channels: Int, fold: StereoDownmix?): String = if (fold == null) "$channels channels folded into stereo by FFmpeg's own levels"
            else "$channels channels folded into stereo by " + (if (fold.extended) "levels extended from ITU-R BS.775" else "ITU-R BS.775") +
                String.format(java.util.Locale.US, ", %.1f dB", fold.gainDb) + (if (fold.leavesBassOut) ", bass channel (LFE) left out" else "") +
                ", a limiter holds peaks above full scale"
    }
}
