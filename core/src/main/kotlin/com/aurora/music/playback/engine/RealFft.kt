package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// 2 * size real samples packed as complex ones, in slices, with bit-reversed bins and the last one in the first: there and back is 4 * size times the input
internal class RealFft(val size: Int) {
    private val bits = Integer.numberOfTrailingZeros(size)
    /** steps of a complex transform, each over [slots] places. */
    val passes = (bits + 1) / 2
    val slots = size / 4
    init { require(size in 4..1_048_576 && size and (size - 1) == 0) }
    private val twiddles = Array(passes) { pass ->
        val quarter = size shr (2 * pass + 2)
        if (quarter < 2) DoubleArray(0) else DoubleArray(quarter * 6).also {
            for (k in 0 until quarter) for (power in 1..3) {
                val angle = 2 * PI * k * power / (4.0 * quarter)
                it[k * 6 + power * 2 - 2] = cos(angle); it[k * 6 + power * 2 - 1] = -sin(angle)
            }
        }
    }
    // by pair, see separate
    private val turnReal = DoubleArray(size / 2); private val turnImaginary = DoubleArray(size / 2)
    init {
        for (pair in 1 until size / 2) {
            val bin = Integer.reverse(pair + Integer.highestOneBit(pair)) ushr (32 - bits)
            turnReal[pair] = cos(PI * bin / size); turnImaginary[pair] = -sin(PI * bin / size)
        }
    }

    /** one pass over the slots from [from] to [until]. */
    fun forward(pass: Int, from: Int, until: Int, real: DoubleArray, imaginary: DoubleArray) {
        val quarter = size shr (2 * pass + 2)
        if (quarter == 0) { pairs(from, until, real, imaginary); return }
        if (quarter == 1) {
            var i = from * 4
            while (i < until * 4) {
                val ar = real[i] + real[i + 2]; val ai = imaginary[i] + imaginary[i + 2]
                val br = real[i + 1] + real[i + 3]; val bi = imaginary[i + 1] + imaginary[i + 3]
                val cr = real[i] - real[i + 2]; val ci = imaginary[i] - imaginary[i + 2]
                val dr = real[i + 1] - real[i + 3]; val di = imaginary[i + 1] - imaginary[i + 3]
                real[i] = ar + br; imaginary[i] = ai + bi
                real[i + 1] = ar - br; imaginary[i + 1] = ai - bi
                real[i + 2] = cr + di; imaginary[i + 2] = ci - dr
                real[i + 3] = cr - di; imaginary[i + 3] = ci + dr
                i += 4
            }
            return
        }
        val w = twiddles[pass]
        var slot = from
        while (slot < until) {
            val first = slot and (quarter - 1)
            val last = min(quarter, first + until - slot)
            var a = (slot - first) * 4 + first; var b = a + quarter; var c = b + quarter; var d = c + quarter
            var t = first * 6
            val end = a + last - first
            while (a < end) {
                val sr = real[a] + real[c]; val si = imaginary[a] + imaginary[c]
                val ur = real[b] + real[d]; val ui = imaginary[b] + imaginary[d]
                val mr = real[a] - real[c]; val mi = imaginary[a] - imaginary[c]
                val nr = real[b] - real[d]; val ni = imaginary[b] - imaginary[d]
                real[a] = sr + ur; imaginary[a] = si + ui
                var r = sr - ur; var i = si - ui
                real[b] = r * w[t + 2] - i * w[t + 3]; imaginary[b] = r * w[t + 3] + i * w[t + 2]
                r = mr + ni; i = mi - nr
                real[c] = r * w[t] - i * w[t + 1]; imaginary[c] = r * w[t + 1] + i * w[t]
                r = mr - ni; i = mi + nr
                real[d] = r * w[t + 4] - i * w[t + 5]; imaginary[d] = r * w[t + 5] + i * w[t + 4]
                a++; b++; c++; d++; t += 6
            }
            slot += last - first
        }
    }

    /** undoes [forward], so its passes go from the last to the first. */
    fun inverse(pass: Int, from: Int, until: Int, real: DoubleArray, imaginary: DoubleArray) {
        val quarter = size shr (2 * pass + 2)
        if (quarter == 0) { pairs(from, until, real, imaginary); return }
        if (quarter == 1) {
            var i = from * 4
            while (i < until * 4) {
                val ar = real[i] + real[i + 1]; val ai = imaginary[i] + imaginary[i + 1]
                val br = real[i] - real[i + 1]; val bi = imaginary[i] - imaginary[i + 1]
                val cr = real[i + 2] + real[i + 3]; val ci = imaginary[i + 2] + imaginary[i + 3]
                val dr = real[i + 2] - real[i + 3]; val di = imaginary[i + 2] - imaginary[i + 3]
                real[i] = ar + cr; imaginary[i] = ai + ci
                real[i + 1] = br - di; imaginary[i + 1] = bi + dr
                real[i + 2] = ar - cr; imaginary[i + 2] = ai - ci
                real[i + 3] = br + di; imaginary[i + 3] = bi - dr
                i += 4
            }
            return
        }
        val w = twiddles[pass]
        var slot = from
        while (slot < until) {
            val first = slot and (quarter - 1)
            val last = min(quarter, first + until - slot)
            var a = (slot - first) * 4 + first; var b = a + quarter; var c = b + quarter; var d = c + quarter
            var t = first * 6
            val end = a + last - first
            while (a < end) {
                val ur = real[b] * w[t + 2] + imaginary[b] * w[t + 3]; val ui = imaginary[b] * w[t + 2] - real[b] * w[t + 3]
                val vr = real[c] * w[t] + imaginary[c] * w[t + 1]; val vi = imaginary[c] * w[t] - real[c] * w[t + 1]
                val xr = real[d] * w[t + 4] + imaginary[d] * w[t + 5]; val xi = imaginary[d] * w[t + 4] - real[d] * w[t + 5]
                val sr = real[a] + ur; val si = imaginary[a] + ui
                val mr = real[a] - ur; val mi = imaginary[a] - ui
                val pr = vr + xr; val pi = vi + xi
                val nr = vr - xr; val ni = vi - xi
                real[a] = sr + pr; imaginary[a] = si + pi
                real[b] = mr - ni; imaginary[b] = mi + nr
                real[c] = sr - pr; imaginary[c] = si - pi
                real[d] = mr + ni; imaginary[d] = mi - nr
                a++; b++; c++; d++; t += 6
            }
            slot += last - first
        }
    }

    private fun pairs(from: Int, until: Int, real: DoubleArray, imaginary: DoubleArray) {
        var i = from * 4
        while (i < until * 4) {
            val r = real[i + 1]; val v = imaginary[i + 1]
            real[i + 1] = real[i] - r; imaginary[i + 1] = imaginary[i] - v
            real[i] += r; imaginary[i] += v
            i += 2
        }
    }

    /** from the packed transform to the real one, for the pairs of bins from [from] to [until], of which there are half the [size]. */
    fun separate(from: Int, until: Int, real: DoubleArray, imaginary: DoubleArray) {
        var pair = from
        if (pair == 0) {
            val r = real[0]; val i = imaginary[0]
            real[0] = 2 * (r + i); imaginary[0] = 2 * (r - i)
            real[1] = 2 * real[1]; imaginary[1] = -2 * imaginary[1]
            pair = 1
        }
        while (pair < until) {
            // a bin and its mirror lie in the same power of two and are each other backwards
            val half = Integer.highestOneBit(pair)
            val end = min(until, half * 2)
            var p = pair + half; var q = half * 5 - 1 - pair
            while (pair < end) {
                val er = real[p] + real[q]; val ei = imaginary[p] - imaginary[q]
                val or = imaginary[p] + imaginary[q]; val oi = real[q] - real[p]
                val c = turnReal[pair]; val s = turnImaginary[pair]
                val tr = or * c - oi * s; val ti = or * s + oi * c
                real[p] = er + tr; imaginary[p] = ei + ti
                real[q] = er - tr; imaginary[q] = ti - ei
                p++; q--; pair++
            }
        }
    }

    /** undoes [separate]. */
    fun join(from: Int, until: Int, real: DoubleArray, imaginary: DoubleArray) {
        var pair = from
        if (pair == 0) {
            val r = real[0]; val i = imaginary[0]
            real[0] = r + i; imaginary[0] = r - i
            real[1] = 2 * real[1]; imaginary[1] = -2 * imaginary[1]
            pair = 1
        }
        while (pair < until) {
            val half = Integer.highestOneBit(pair)
            val end = min(until, half * 2)
            var p = pair + half; var q = half * 5 - 1 - pair
            while (pair < end) {
                val er = real[p] + real[q]; val ei = imaginary[p] - imaginary[q]
                val tr = real[p] - real[q]; val ti = imaginary[p] + imaginary[q]
                val c = turnReal[pair]; val s = turnImaginary[pair]
                val or = tr * c + ti * s; val oi = ti * c - tr * s
                real[p] = er - oi; imaginary[p] = ei + or
                real[q] = er + oi; imaginary[q] = or - ei
                p++; q--; pair++
            }
        }
    }

    /** the whole way from packed samples to real bins, off the audio thread. */
    fun spectrum(real: DoubleArray, imaginary: DoubleArray) {
        for (pass in 0 until passes) forward(pass, 0, slots, real, imaginary)
        separate(0, size / 2, real, imaginary)
    }
}
