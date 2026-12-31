package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Binary64 radix-2 FFT. Tables and work buffers are created before processing begins. */
class PrecisionFft(val size: Int) {
    init { require(size in 2..1_048_576 && size and (size - 1) == 0) }
    private val realTwiddle = DoubleArray(size / 2) { cos(-2.0 * PI * it / size) }
    private val imaginaryTwiddle = DoubleArray(size / 2) { sin(-2.0 * PI * it / size) }
    private val reversed = IntArray(size) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(size)) }

    fun transform(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean) {
        require(real.size >= size && imaginary.size >= size && real !== imaginary)
        var i = 0
        while (i < size) {
            val j = reversed[i]
            if (j > i) {
                val r = real[i]; real[i] = real[j]; real[j] = r
                val v = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = v
            }
            i++
        }
        var length = 2
        while (length <= size) {
            val half = length / 2
            val step = size / length
            var start = 0
            while (start < size) {
                var k = 0
                while (k < half) {
                    val even = start + k; val odd = even + half; val table = k * step
                    val c = realTwiddle[table]
                    val s = if (inverse) -imaginaryTwiddle[table] else imaginaryTwiddle[table]
                    val r = real[odd] * c - imaginary[odd] * s
                    val v = real[odd] * s + imaginary[odd] * c
                    val er = real[even]; val ei = imaginary[even]
                    real[even] = er + r; imaginary[even] = ei + v
                    real[odd] = er - r; imaginary[odd] = ei - v
                    k++
                }
                start += length
            }
            length *= 2
        }
        if (inverse) {
            val scale = 1.0 / size
            i = 0
            while (i < size) { real[i] *= scale; imaginary[i] *= scale; i++ }
        }
    }
}

enum class ConvolutionTailMode { TRUNCATE_AT_INPUT, FULL }

/** an impulse in the frequency domain, small parts first and bigger ones later. Nothing changes it, so its convolvers share one. */
class ConvolutionSpectra(impulseLeft: DoubleArray, impulseRight: DoubleArray, val blockSize: Int = 1024,
    impulseLeftToRight: DoubleArray? = null, impulseRightToLeft: DoubleArray? = null) {
    /** the parts of one path, from the first to the last that isn't silent. */
    internal class Path(val real: Array<DoubleArray>, val imaginary: Array<DoubleArray>) { val partitions = real.size }

    /** parts of [size] frames from [start] on, whose work is spread evenly over [blocks] blocks. */
    internal class Level(val size: Int, val blocks: Int, start: Int, end: Int, impulses: Array<DoubleArray?>, lengths: IntArray) {
        val fft = RealFft(size)
        /** by input + 2 * output. */
        val paths: Array<Path?>
        val partitions: Int
        // what to do in which order, and where the work of each block ends
        val steps: IntArray
        val shares = IntArray(blocks + 1)
        init {
            val scale = 1.0 / (8.0 * size)
            val made = HashMap<DoubleArray, Path>()
            paths = Array(4) { index ->
                val impulse = impulses[index]; val length = minOf(end, lengths[index])
                if (impulse == null || length <= start) null
                else impulses.indices.firstOrNull { it < index && impulses[it] === impulse }?.let { made[impulse] } ?: run {
                    val count = (length - start + size - 1) / size
                    val real = Array(count) { DoubleArray(size) }; val imaginary = Array(count) { DoubleArray(size) }
                    for (part in 0 until count) {
                        val from = start + part * size
                        for (i in 0 until minOf(size, length - from)) (if (i and 1 == 0) real else imaginary)[part][i shr 1] = impulse[from + i] * scale
                        fft.spectrum(real[part], imaginary[part])
                    }
                    Path(real, imaginary).also { made[impulse] = it }
                }
            }
            partitions = paths.maxOf { it?.partitions ?: 0 }
            val list = ArrayList<IntArray>(); val costs = ArrayList<Double>()
            fun slices(kind: Int, channel: Int, pass: Int, places: Int, cost: Double, least: Int = 64) {
                val slice = maxOf(places / (blocks * 4), minOf(places, least))
                for (from in 0 until places step slice) { list += intArrayOf(kind, channel, pass, from, from + slice); costs += cost * slice / places }
            }
            for (input in 0..1) if (paths[input] != null || paths[input + 2] != null) {
                for (pass in 0 until fft.passes) slices(FORWARD, input, pass, fft.slots, size * passCost(size, pass))
                slices(SEPARATE, input, 0, size / 2, size * TURN_COST)
            }
            for (output in 0..1) if (paths[output * 2] != null || paths[output * 2 + 1] != null) {
                slices(CLEAR, output, 0, size, 0.0, size)
                // two parts at a time in long runs, which memory is good at
                for (path in output * 2..output * 2 + 1) for (part in 0 until (paths[path]?.partitions ?: 0) step 2)
                    slices(MULTIPLY, path, part, size, size.toDouble() * minOf(2, paths[path]!!.partitions - part), minOf(1_024, size / blocks * 2))
                slices(JOIN, output, 0, size / 2, size * TURN_COST)
                for (pass in fft.passes - 1 downTo 0) slices(INVERSE, output, pass, fft.slots, size * passCost(size, pass))
            }
            steps = IntArray(list.size * STEP) { list[it / STEP][it % STEP] }
            val total = costs.sum(); var spent = 0.0; var share = 1
            for (i in costs.indices) { spent += costs[i]; while (share < blocks && spent >= total * share / blocks) shares[share++] = i + 1 }
            java.util.Arrays.fill(shares, share, blocks + 1, list.size)
        }
        fun hasInput(input: Int) = paths[input] != null || paths[input + 2] != null
        fun hasOutput(output: Int) = paths[output * 2] != null || paths[output * 2 + 1] != null
    }

    val tailFrames: Int = maxOf(impulseLeft.size, impulseRight.size,
        impulseLeftToRight?.size ?: 0, impulseRightToLeft?.size ?: 0) - 1
    internal val levels: Array<Level>
    init {
        require(blockSize in 16..4096 && blockSize and (blockSize - 1) == 0)
        val impulses = arrayOf(impulseLeft, impulseRightToLeft, impulseLeftToRight, impulseRight)
        for (impulse in impulses) if (impulse != null)
            require(impulse.isNotEmpty() && impulse.size <= PrecisionConvolver.MAX_IR_FRAMES && impulse.all(Double::isFinite))
        val lengths = IntArray(4) { index -> impulses[index]?.let { impulse -> impulse.indexOfLast { it != 0.0 } + 1 } ?: 0 }
        val plan = plan(maxOf(1, lengths.max()), blockSize, lengths.count { it > 0 })
        levels = Array(plan.size) { i ->
            Level(plan[i] * blockSize, plan[i], start(plan[i]) * blockSize, if (i == plan.lastIndex) Int.MAX_VALUE else start(plan[i + 1]) * blockSize, impulses, lengths)
        }
    }

    internal companion object {
        const val FORWARD = 0; const val SEPARATE = 1; const val MULTIPLY = 2; const val JOIN = 3; const val INVERSE = 4; const val CLEAR = 5
        const val STEP = 5
        // for each bin, in products of one part
        private const val TURN_COST = .8
        private const val LARGEST = 32_768

        // the first passes reach further than the fast cache, the last one has nothing to turn
        private fun passCost(size: Int, pass: Int) = (size shr (2 * pass)).let { if (it > 2_048) 2.0 else if (it > 4) 1.0 else .5 }

        /** the first block of the impulse that parts of so many blocks can take: they are heard once they are collected and worked out. */
        private fun start(blocks: Int) = if (blocks == 1) 0 else 2 * blocks - 1

        /** the sizes of the parts in blocks that take the least work. */
        private fun plan(frames: Int, blockSize: Int, paths: Int): IntArray {
            val end = (frames + blockSize - 1) / blockSize
            fun cost(blocks: Int, until: Int) = paths * ((until - start(blocks) + blocks - 1) / blocks).toDouble() +
                4 * (TURN_COST + (0 until (Integer.numberOfTrailingZeros(blocks * blockSize) + 1) / 2).sumOf { passCost(blocks * blockSize, it) })
            fun best(from: Int): Pair<Double, List<Int>> {
                var least = cost(from, end) to listOf(from)
                var next = from * 2
                while (next * blockSize <= LARGEST && start(next) < end) {
                    val rest = best(next); val all = cost(from, start(next)) + rest.first
                    if (all < least.first) least = all to listOf(from) + rest.second
                    next *= 2
                }
                return least
            }
            return best(1).second.toIntArray()
        }

        /** what a convolver of an impulse with so many [channels] keeps, with its spectra. One channel serves both sides. */
        fun bytes(frames: Long, channels: Int, blockSize: Int): Long {
            val plan = plan(frames.toInt(), blockSize, maxOf(2, channels))
            return plan.indices.sumOf { i ->
                val size = plan[i] * blockSize.toLong()
                val end = if (i == plan.lastIndex) frames else start(plan[i + 1]) * blockSize.toLong()
                val parts = (end - start(plan[i]) * blockSize + size - 1) / size
                size * 16 * (parts * channels + (parts + 1) * 2 + 6)
            }
        }
    }
}

/**
 * Stereo partitioned convolution. Preparation owns all allocations; processing has
 * one owner, no locks, no allocation and at most one block of pending output. [queueInput] may
 * consume fewer frames than supplied: callers must drain [readOutput] and retry the remainder.
 * No leading silence is inserted. Block collection adds up to blockSize-1 frames of buffering.
 * Truncated EOS returns exactly the input frame count. FULL returns input + max(IR lengths)-1
 * frames for nonempty input. Neither mode exposes zero-padding beyond that explicit contract.
 */
class PrecisionConvolver(private val spectra: ConvolutionSpectra) {
    constructor(impulseLeft: DoubleArray, impulseRight: DoubleArray, blockSize: Int = 1024,
        impulseLeftToRight: DoubleArray? = null, impulseRightToLeft: DoubleArray? = null) :
        this(ConvolutionSpectra(impulseLeft, impulseRight, blockSize, impulseLeftToRight, impulseRightToLeft))

    val blockSize: Int = spectra.blockSize
    val tailFrames: Int = spectra.tailFrames
    private val stages = Array(spectra.levels.size) { Stage(spectra.levels[it], blockSize) }
    private val inputLeft = DoubleArray(blockSize)
    private val inputRight = DoubleArray(blockSize)
    private val outputLeft = DoubleArray(blockSize)
    private val outputRight = DoubleArray(blockSize)
    private var inputCount = 0
    private var outputCount = 0
    private var outputPosition = 0
    private var inputFrames = 0L
    private var producedFrames = 0L
    private var endTarget = -1L
    val bufferedInputFrames: Int get() = inputCount
    val availableOutputFrames: Int get() = outputCount - outputPosition
    val isEnded: Boolean get() = endTarget >= 0 && producedFrames >= endTarget && availableOutputFrames == 0

    fun queueInput(input: DoubleArray, offsetFrames: Int, frames: Int): Int {
        require(offsetFrames >= 0 && frames >= 0 && (offsetFrames.toLong() + frames) * 2 <= input.size)
        check(endTarget < 0) { "Input after EOS" }
        if (availableOutputFrames > 0) return 0
        val count = minOf(frames, blockSize - inputCount)
        var src = offsetFrames * 2
        var i = 0
        while (i < count) {
            val l = input[src++]; val r = input[src++]
            inputLeft[inputCount] = if (l.isFinite()) l else 0.0
            inputRight[inputCount++] = if (r.isFinite()) r else 0.0
            i++
        }
        inputFrames += count
        if (inputCount == blockSize) produce(blockSize)
        return count
    }

    fun queueEndOfInput(mode: ConvolutionTailMode = ConvolutionTailMode.TRUNCATE_AT_INPUT) {
        if (endTarget >= 0) return
        endTarget = inputFrames + if (mode == ConvolutionTailMode.FULL && inputFrames > 0) tailFrames else 0
    }

    fun readOutput(output: DoubleArray, offsetFrames: Int, maxFrames: Int): Int {
        require(offsetFrames >= 0 && maxFrames >= 0 && (offsetFrames.toLong() + maxFrames) * 2 <= output.size)
        if (maxFrames == 0) return 0
        if (availableOutputFrames == 0 && endTarget > producedFrames) {
            java.util.Arrays.fill(inputLeft, inputCount, blockSize, 0.0)
            java.util.Arrays.fill(inputRight, inputCount, blockSize, 0.0)
            produce(minOf(blockSize.toLong(), endTarget - producedFrames).toInt())
        }
        val count = minOf(maxFrames, availableOutputFrames)
        var dst = offsetFrames * 2
        var i = 0
        while (i < count) {
            output[dst++] = outputLeft[outputPosition]
            output[dst++] = outputRight[outputPosition++]
            i++
        }
        return count
    }

    fun reset() {
        for (stage in stages) stage.reset()
        inputLeft.fill(0.0); inputRight.fill(0.0)
        outputLeft.fill(0.0); outputRight.fill(0.0)
        inputCount = 0; outputCount = 0; outputPosition = 0
        inputFrames = 0; producedFrames = 0; endTarget = -1
    }

    /** goes on where [previous] is, which may go on as well. Only for the same spectra. */
    fun copyStateFrom(previous: PrecisionConvolver): Boolean {
        if (spectra !== previous.spectra || previous === this ||
            inputCount != 0 || previous.inputCount != 0 || availableOutputFrames != 0 || previous.availableOutputFrames != 0 ||
            endTarget >= 0 || previous.endTarget >= 0 || !stages.all { it.canTake }) return false
        for (i in stages.indices) stages[i].copyStateFrom(previous.stages[i])
        inputFrames = previous.inputFrames; producedFrames = previous.producedFrames
        outputCount = 0; outputPosition = 0
        return true
    }

    private fun produce(validFrames: Int) {
        outputLeft.fill(0.0); outputRight.fill(0.0)
        for (stage in stages) stage.process(inputLeft, inputRight, outputLeft, outputRight)
        inputCount = 0; outputPosition = 0; outputCount = validFrames
        producedFrames += validFrames
    }

    /** the parts of one size: input is collected in a slot of the history, transformed there and multiplied with every part. */
    private class Stage(private val level: ConvolutionSpectra.Level, private val block: Int) {
        private val fft = level.fft
        private val size = level.size
        private val blocks = level.blocks
        private val slots = level.partitions + 1
        // by input
        private val histories = Array(2) { if (level.hasInput(it)) History(slots, size) else null }
        // by output: in the works, heard now, heard before
        private val outputs = Array(2) { if (level.hasOutput(it)) Output(size) else null }
        private var filling = 0
        private var phase = 0
        private var jobs = 0
        private var finished = 0

        fun process(inputLeft: DoubleArray, inputRight: DoubleArray, outputLeft: DoubleArray, outputRight: DoubleArray) {
            histories[0]?.write(filling, phase, inputLeft, block)
            histories[1]?.write(filling, phase, inputRight, block)
            if (++phase == blocks) {
                phase = 0
                if (blocks > 1 && jobs > 0) finish()
                if (jobs < Int.MAX_VALUE) jobs++
                filling = (filling + 1) % slots
                histories[0]?.own(filling); histories[1]?.own(filling)
            }
            if (jobs > 0) work(level.shares[phase], level.shares[phase + 1])
            if (blocks == 1) finish()
            outputs[0]?.read(phase, finished, outputLeft, block)
            outputs[1]?.read(phase, finished, outputRight, block)
        }

        private fun finish() {
            outputs[0]?.turn(); outputs[1]?.turn()
            if (finished < 2) finished++
        }

        private fun work(from: Int, until: Int) {
            val steps = level.steps
            val newest = (filling + slots - 1) % slots
            var at = from * ConvolutionSpectra.STEP
            while (at < until * ConvolutionSpectra.STEP) {
                val channel = steps[at + 1]; val pass = steps[at + 2]; val first = steps[at + 3]; val last = steps[at + 4]
                when (steps[at]) {
                    ConvolutionSpectra.FORWARD -> histories[channel]!!.let { fft.forward(pass, first, last, it.real[newest], it.imaginary[newest]) }
                    ConvolutionSpectra.SEPARATE -> histories[channel]!!.let { fft.separate(first, last, it.real[newest], it.imaginary[newest]) }
                    ConvolutionSpectra.MULTIPLY -> multiply(channel, pass, newest, first, last)
                    ConvolutionSpectra.CLEAR -> outputs[channel]!!.let { it.real.fill(0.0); it.imaginary.fill(0.0) }
                    ConvolutionSpectra.JOIN -> outputs[channel]!!.let { fft.join(first, last, it.real, it.imaginary) }
                    else -> outputs[channel]!!.let { fft.inverse(pass, first, last, it.real, it.imaginary) }
                }
                at += ConvolutionSpectra.STEP
            }
        }

        // two parts of a path, as far as there is input for them
        private fun multiply(index: Int, part: Int, newest: Int, from: Int, until: Int) {
            val path = level.paths[index]!!; val history = histories[index and 1]!!; val target = outputs[index shr 1]!!
            val parts = minOf(path.partitions, jobs)
            if (part >= parts) return
            val slot = (newest - part + slots) % slots
            if (part + 1 < parts) {
                val older = (slot - 1 + slots) % slots
                add(path.real[part], path.imaginary[part], history.real[slot], history.imaginary[slot],
                    path.real[part + 1], path.imaginary[part + 1], history.real[older], history.imaginary[older], target.real, target.imaginary, from, until)
            } else add(path.real[part], path.imaginary[part], history.real[slot], history.imaginary[slot], target.real, target.imaginary, from, until)
        }

        private fun add(ar: DoubleArray, ai: DoubleArray, br: DoubleArray, bi: DoubleArray, yr: DoubleArray, yi: DoubleArray, from: Int, until: Int) {
            var i = from
            if (i == 0) { yr[0] += ar[0] * br[0]; yi[0] += ai[0] * bi[0]; i = 1 }
            while (i < until) {
                yr[i] += ar[i] * br[i] - ai[i] * bi[i]
                yi[i] += ar[i] * bi[i] + ai[i] * br[i]
                i++
            }
        }

        private fun add(ar: DoubleArray, ai: DoubleArray, br: DoubleArray, bi: DoubleArray, cr: DoubleArray, ci: DoubleArray,
            dr: DoubleArray, di: DoubleArray, yr: DoubleArray, yi: DoubleArray, from: Int, until: Int) {
            var i = from
            // the first bin holds two real ones
            if (i == 0) { yr[0] += ar[0] * br[0] + cr[0] * dr[0]; yi[0] += ai[0] * bi[0] + ci[0] * di[0]; i = 1 }
            while (i < until) {
                yr[i] += ar[i] * br[i] - ai[i] * bi[i] + (cr[i] * dr[i] - ci[i] * di[i])
                yi[i] += ar[i] * bi[i] + ai[i] * br[i] + (cr[i] * di[i] + ci[i] * dr[i])
                i++
            }
        }

        // the counters decide what is valid, so nothing has to be cleared
        fun reset() { filling = 0; phase = 0; jobs = 0; finished = 0; histories[0]?.own(0); histories[1]?.own(0) }

        val canTake: Boolean get() = histories.all { it?.canTake != false }

        fun copyStateFrom(other: Stage) {
            val newest = (other.filling + slots - 1) % slots
            for (i in 0..1) {
                histories[i]?.copyStateFrom(other.histories[i]!!, other.filling, newest, other.phase * block / 2)
                outputs[i]?.copyStateFrom(other.outputs[i]!!)
            }
            filling = other.filling; phase = other.phase; jobs = other.jobs; finished = other.finished
        }
    }

    /** the spectra of the latest input. One that takes over reads them where they are, whoever wants to write there first hands them on. */
    private class History(private val slots: Int, private val size: Int) {
        val real = Array(slots) { DoubleArray(size) }
        val imaginary = Array(slots) { DoubleArray(size) }
        // the own arrays of the slots that are only read here
        private val spareReal = arrayOfNulls<DoubleArray>(slots)
        private val spareImaginary = arrayOfNulls<DoubleArray>(slots)
        private var next: History? = null

        fun write(slot: Int, phase: Int, input: DoubleArray, block: Int) {
            val r = real[slot]; val i = imaginary[slot]
            val from = phase * block / 2; val count = block / 2
            for (k in 0 until count) { r[from + k] = settled(input[k * 2]); i[from + k] = settled(input[k * 2 + 1]) }
            java.util.Arrays.fill(r, size / 2 + from, size / 2 + from + count, 0.0)
            java.util.Arrays.fill(i, size / 2 + from, size / 2 + from + count, 0.0)
        }

        fun own(slot: Int) {
            val spare = spareReal[slot]
            if (spare != null) {
                real[slot] = spare; imaginary[slot] = spareImaginary[slot]!!
                spareReal[slot] = null; spareImaginary[slot] = null
                return
            }
            var reader = next
            while (reader != null) {
                if (reader.real[slot] === real[slot]) {
                    real[slot] = reader.spareReal[slot]!!; imaginary[slot] = reader.spareImaginary[slot]!!
                    reader.spareReal[slot] = null; reader.spareImaginary[slot] = null
                    return
                }
                reader = reader.next
            }
        }

        // one that others read from can't let go of its slots
        val canTake: Boolean get() = next == null

        fun copyStateFrom(other: History, filling: Int, newest: Int, filled: Int) {
            for (slot in 0 until slots) if (slot == filling || slot == newest) {
                own(slot)
                val count = if (slot == newest) size else filled
                System.arraycopy(other.real[slot], 0, real[slot], 0, count)
                System.arraycopy(other.imaginary[slot], 0, imaginary[slot], 0, count)
                if (slot != newest) {
                    java.util.Arrays.fill(real[slot], size / 2, size / 2 + filled, 0.0)
                    java.util.Arrays.fill(imaginary[slot], size / 2, size / 2 + filled, 0.0)
                }
            } else {
                if (spareReal[slot] == null) { spareReal[slot] = real[slot]; spareImaginary[slot] = imaginary[slot] }
                real[slot] = other.real[slot]; imaginary[slot] = other.imaginary[slot]
            }
            var last = other
            while (last.next != null && last.next !== this) last = last.next!!
            last.next = this
        }
    }

    private class Output(private val size: Int) {
        var real = DoubleArray(size); var imaginary = DoubleArray(size)
        private var readyReal = DoubleArray(size); private var readyImaginary = DoubleArray(size)
        private var lastReal = DoubleArray(size); private var lastImaginary = DoubleArray(size)

        fun turn() {
            val r = lastReal; val i = lastImaginary
            lastReal = readyReal; lastImaginary = readyImaginary
            readyReal = real; readyImaginary = imaginary
            real = r; imaginary = i
        }

        fun read(phase: Int, finished: Int, output: DoubleArray, block: Int) {
            if (finished > 0) add(readyReal, readyImaginary, phase * block / 2, output, block)
            // the second half of the sound before this one still rings
            if (finished > 1) add(lastReal, lastImaginary, (size + phase * block) / 2, output, block)
        }

        private fun add(r: DoubleArray, i: DoubleArray, from: Int, output: DoubleArray, block: Int) {
            for (k in 0 until block / 2) { output[k * 2] += r[from + k]; output[k * 2 + 1] += i[from + k] }
        }

        fun copyStateFrom(other: Output) {
            other.real.copyInto(real); other.imaginary.copyInto(imaginary)
            other.readyReal.copyInto(readyReal); other.readyImaginary.copyInto(readyImaginary)
            System.arraycopy(other.lastReal, size / 2, lastReal, size / 2, size / 2)
            System.arraycopy(other.lastImaginary, size / 2, lastImaginary, size / 2, size / 2)
        }
    }

    companion object {
        /** 5.5 seconds at 192 kHz, about 70 MiB of spectra and history for two paths. */
        const val MAX_IR_FRAMES = 1_048_576
    }
}
