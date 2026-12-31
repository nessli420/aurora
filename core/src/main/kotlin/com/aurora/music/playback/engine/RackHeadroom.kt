package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.ImpulseResponse
import kotlin.math.*

data class RackHeadroom(val sampleRate: Int, val estimatedBoostDb: Double, val attenuationDb: Double,
    val nonlinear: Boolean, val firBound: Boolean) {
    val gain: Double get() = 10.0.pow(attenuationDb / 20.0)
    fun description(): String = if (gain == 0.0) "Auto headroom muted · Excessive gain" else java.lang.String.format(java.util.Locale.ROOT,
        "Auto headroom %.1f dB at %.1f kHz%s", attenuationDb, sampleRate / 1000.0,
        if (nonlinear) " · Linear estimate; nonlinear stages excluded" else if (firBound) " · Linear estimate with the impulse response" else " · Linear estimate")
}

/**
 * The loudest steady tone at any frequency. Every point of the graph is known as an exact response from the two inputs plus a
 * radius around it, for what depends on the level or on time: a compressor plays anywhere between its range and its make-up
 * gain. Only what really adds up in one place, at one frequency, is counted.
 */
object RackHeadroomAnalyzer {
    fun analyze(rack: ProcessingRack, rate: Int, impulse: ImpulseResponse?, impulseMap: Map<String, ImpulseResponse> = emptyMap(),
        // stages in front of all inputs of the rack
        front: List<ProcessingRackNode> = emptyList()): RackHeadroom {
        require(rate in 8_000..768_000)
        val top = rate * .499999
        val nodes = rack.nodes
        val index = nodes.withIndex().associate { it.value.id to it.index }
        fun source(input: RackInput) = if (input.source == RackInput.INPUT) -1 else index.getValue(input.source)
        val inputs = nodes.mapIndexed { i, node -> node.inputs ?: listOf(RackInput(nodes.getOrNull(i - 1)?.id ?: RackInput.INPUT)) }
        val outputs = rack.output ?: listOf(RackInput(nodes.lastOrNull()?.id ?: RackInput.INPUT))
        val used = BooleanArray(nodes.size)
        fun visit(edges: List<RackInput>) { edges.map(::source).filter { it >= 0 && !used[it] }.forEach { used[it] = true; visit(inputs[it]) } }
        visit(outputs)
        val before = front.filter { it.runs }
        val beforeStages = before.map { stage(it, rate, null) }
        val firs = nodes.map { node -> if (node.kind == RackNodeKind.CONVOLUTION && node.runs) (if (node.impulseId == null) impulse else impulseMap[node.impulseId]) else null }
        val stages = nodes.mapIndexed { i, node -> if (!used[i] || !node.runs) null else stage(node, rate, firs[i]) }
        val sources = inputs.map { edges -> IntArray(edges.size) { source(edges[it]) } }
        val outputSources = IntArray(outputs.size) { source(outputs[it]) }
        val input = Spread()
        val fields = Array(nodes.size) { Spread() }
        val own = Spread(); val sum = Spread()
        var maximumLog = Double.NEGATIVE_INFINITY
        for (frequency in frequencies(nodes.filterIndexed { i, node -> used[i] && node.runs } + before, top)) {
            val w = 2 * PI * frequency / rate
            input.clear(); input.direct(1.0, 1.0)
            for (i in before.indices) {
                own.clear(); beforeStages[i](w, own)
                if (before[i].wet < 1f) own.blend(before[i].wet.toDouble(), before[i].eqChannel)
                sum.through(own, input); input.set(sum)
            }
            for (i in nodes.indices) if (used[i]) {
                sum.collect(inputs[i], sources[i], input, fields)
                val stage = stages[i]
                if (stage == null) fields[i].set(sum) else {
                    own.clear(); stage(w, own)
                    if (nodes[i].wet < 1f && nodes[i].kind != RackNodeKind.MULTIBAND) own.blend(nodes[i].wet.toDouble(), nodes[i].eqChannel)
                    fields[i].through(own, sum)
                }
            }
            sum.collect(outputs, outputSources, input, fields)
            maximumLog = max(maximumLog, sum.level())
        }
        val boost = when (maximumLog) {
            Double.POSITIVE_INFINITY -> Double.MAX_VALUE
            Double.NEGATIVE_INFINITY -> -600.0
            else -> 20 * maximumLog / ln(10.0)
        }
        return RackHeadroom(rate, boost, if (boost > .001) -boost - 1.0 else 0.0,
            nodes.indices.any { used[it] && nodes[it].runs && distorts(nodes[it]) }, nodes.indices.any { used[it] && firs[it] != null })
    }

    private fun distorts(node: ProcessingRackNode) = when (node.kind) {
        RackNodeKind.SATURATION, RackNodeKind.LEGACY_DSP -> node.audio.dspSaturation > 0
        RackNodeKind.TONE -> (node.tone ?: RackTone.STORED).bends
        else -> false
    }

    private fun frequencies(nodes: List<ProcessingRackNode>, top: Double): DoubleArray {
        val points = sortedSetOf(0.0, top)
        repeat(2048) { points += 1.0 * top.pow(it / 2047.0) }
        fun around(hz: Double, q: Double) { for (offset in -8..8) points += (hz * (1 + offset / (32.0 * max(q, .1)))).coerceIn(0.0, top) }
        for (node in nodes) {
            if (node.kind == RackNodeKind.EQ || node.kind == RackNodeKind.LEGACY_DSP) node.audio.dspParametric.filter { it.isEnabled }.forEach { band ->
                around(band.freqHz.toDouble(), band.q.toDouble())
                band.coefficients?.let { c ->
                    if (c[4] > 0 && c[3] * c[3] < 4 * c[4]) {
                        val radius = sqrt(c[4])
                        val angle = acos((-c[3] / (2 * radius)).coerceIn(-1.0, 1.0))
                        for (offset in listOf(-8.0, -4.0, -2.0, -1.0, -.5, -.25, 0.0, .25, .5, 1.0, 2.0, 4.0, 8.0))
                            points += ((angle + offset * (1 - radius)) * top / PI).coerceIn(0.0, top)
                    }
                }
            }
            if (node.kind == RackNodeKind.DYNAMIC_EQ) (node.dynamic ?: RackDynamicEq()).let { around(it.frequencyHz, it.q); around(it.detectorHz, it.detectorQ) }
        }
        return points.toDoubleArray()
    }

    /** writes the response of one stage at one frequency, its own dry share aside. */
    private fun stage(node: ProcessingRackNode, rate: Int, fir: ImpulseResponse?): (Double, Spread) -> Unit = when (node.kind) {
        RackNodeKind.EQ -> {
            val bank = ProductionEqCoefficients.build(node.audio, rate)
            val phased = if (node.phase == RackEqPhase.MINIMUM) null else PhasedEq.design(bank, node.phase, rate)
            val h = DoubleArray(2)
            val left = node.eqChannel != RackEqChannel.RIGHT; val right = node.eqChannel != RackEqChannel.LEFT
            ({ w, out ->
                if (phased != null) phased.near(w, h) else response(bank, w, h)
                out.c[0] = if (left) h[0] else 1.0; out.c[1] = if (left) h[1] else 0.0
                out.c[6] = if (right) h[0] else 1.0; out.c[7] = if (right) h[1] else 0.0
            })
        }
        RackNodeKind.CONVOLUTION -> {
            val gains = fir?.peakMatrix(rate); val makeup = 10.0.pow(node.audio.dspConvMakeupDb / 20.0)
            ({ _, out -> if (gains == null) out.direct(1.0, 1.0) else for (i in 0..3) out.r[i] = gains[i] * makeup })
        }
        RackNodeKind.UTILITY -> utility(node.utility ?: RackUtility(), rate)
        RackNodeKind.DYNAMIC_EQ -> dynamicEq(node.dynamic ?: RackDynamicEq(), rate)
        RackNodeKind.MULTIBAND -> multiband(node.multiband ?: RackMultiband(), node.wet.toDouble(), rate)
        RackNodeKind.LOUDNESS -> loudness(node.loudness ?: RackLoudness.STORED, rate)
        RackNodeKind.DYNAMICS -> dynamics(node.dynamics ?: RackDynamicsEffect(), rate)
        RackNodeKind.TONE -> tone(node.tone ?: RackTone.STORED, rate)
        RackNodeKind.SPACE -> space(node.space ?: RackSpace(), rate)
        RackNodeKind.MODULATION -> (node.modulation ?: RackModulation()).let { m -> { _, out -> when {
            m.depth == 0.0 -> out.direct(1.0, 1.0)
            m.mode == RackModulationMode.TREMOLO -> out.between(1 - m.depth, 1.0)
            m.mode == RackModulationMode.VIBRATO -> out.anyPhase(1.0)
            else -> { out.anyPhase(m.depth * .5 / (1 - abs(m.feedback))); out.direct(1 - m.depth * .5, 1 - m.depth * .5) }
        } } }
        RackNodeKind.LIMITER -> { _, out -> out.between(0.0, 1.0) }
        RackNodeKind.ALIGNMENT_DELAY -> { _, out -> out.direct(1.0, 1.0) }
        else -> effects(node, rate)
    }

    private fun effects(node: ProcessingRackNode, rate: Int): (Double, Spread) -> Unit {
        val eq = if (node.kind == RackNodeKind.LEGACY_DSP) ProductionEqCoefficients.build(node.audio, rate) else emptyArray()
        val params = ProductionSerialRack.params(node.kind, node.audio)
        val c = PrecisionDspCoeffBuilder.build(params, rate)
        val left = c.preampLin * c.balL * c.trimL; val right = c.preampLin * c.balR * c.trimR
        val mid = (1 + c.width) / 2; val side = (1 - c.width) / 2
        val between = c.satDrive > 0 || c.compEnabled || params.limiterEnabled
        val moved = c.delayL > 0 || c.delayR > 0
        val h = DoubleArray(2); val cross = DoubleArray(2)
        return { w, out ->
            response(eq, w, h)
            var re = 0.0; var im = 0.0
            if (c.crossfeedAmt > 0) {
                val a = c.crossfeedLpfA; val dr = 1 - a * cos(w); val di = a * sin(w)
                val scale = c.crossfeedAmt * (1 - a) / (dr * dr + di * di)
                val turnRe = cos(w * c.crossfeedDelay); val turnIm = -sin(w * c.crossfeedDelay)
                re = scale * (turnRe * dr + turnIm * di); im = scale * (turnIm * dr - turnRe * di)
            } else if (c.crossfeed.share > 0) { c.crossfeed.response(w, cross); re = cross[0]; im = cross[1] }
            for (i in 0..3) {
                val straight = if (i == 0 || i == 3) mid else side; val crossed = if (i == 0 || i == 3) side else mid
                val gain = if (i % 2 == 0) left else right
                // a classic crossfeed only adds, the others take off what they give away
                val moves = if (c.crossfeedAmt > 0) crossed else crossed - straight
                val tr = (straight + re * moves) * gain; val ti = im * moves * gain
                out.c[i * 2] = tr * h[0] - ti * h[1]; out.c[i * 2 + 1] = tr * h[1] + ti * h[0]
            }
            if (moved) for (i in 0..3) { out.r[i] = out.size(i); out.c[i * 2] = 0.0; out.c[i * 2 + 1] = 0.0 }
            else if (between) out.halve()
        }
    }

    private fun utility(u: RackUtility, rate: Int): (Double, Spread) -> Unit {
        val dc = exp(-2 * PI * 10 / rate)
        val high = arrayOf(filter(FilterType.HIGH_PASS, u.monoBassHz.coerceAtLeast(20.0), rate))
        val h = DoubleArray(2)
        return { w, out ->
            var sr = 1.0; var si = 0.0
            if (u.monoBassHz > 0) { response(high, w, h); sr = h[0]; si = h[1] }
            var br = 1.0; var bi = 0.0
            if (u.dcBlock) { onePole(w, dc, (1 + dc) * .5, h); br = h[0]; bi = h[1] }
            // left and right after the bass has been made mono
            for (row in 0..1) for (column in 0..1) {
                val own = if (row == 0) (if (column == 0) u.ll else u.lr) else if (column == 0) u.rl else u.rr
                val other = if (row == 0) (if (column == 0) u.lr else u.ll) else if (column == 0) u.rr else u.rl
                val tr = own * (1 + sr) / 2 + other * (1 - sr) / 2; val ti = (own - other) * si / 2
                val i = row * 2 + column
                out.c[i * 2] = tr * br - ti * bi; out.c[i * 2 + 1] = tr * bi + ti * br
            }
        }
    }

    private fun dynamicEq(d: RackDynamicEq, rate: Int): (Double, Spread) -> Unit {
        val makeup = 10.0.pow(d.dynamics.makeupDb / 20)
        val detector = arrayOf(PrecisionDspCoeffBuilder.band(FilterType.BAND_PASS.code, d.detectorHz, 0.0, d.detectorQ, rate))
        val still = d.dynamics.ratio == 1.0 || d.dynamics.rangeDb == 0.0
        val steps = Array(if (still) 1 else 9) { arrayOf(PrecisionDspCoeffBuilder.band(0, d.frequencyHz,
            (if (d.upward) 1 else -1) * d.dynamics.rangeDb * it / 8, d.q, rate)) }
        return { w, out -> when {
            d.dynamics.mute -> Unit
            d.dynamics.solo -> out.filters(arrayOf(detector), w, 1.0)
            else -> out.filters(steps, w, makeup)
        } }
    }

    private fun multiband(m: RackMultiband, wet: Double, rate: Int): (Double, Spread) -> Unit {
        val lowPass = filter(FilterType.LOW_PASS, m.lowHz, rate); val lowHigh = filter(FilterType.HIGH_PASS, m.lowHz, rate)
        val highLow = filter(FilterType.LOW_PASS, m.highHz, rate); val highPass = filter(FilterType.HIGH_PASS, m.highHz, rate)
        val banks = arrayOf(arrayOf(lowPass, lowPass, filter(FilterType.ALL_PASS, m.highHz, rate)),
            arrayOf(lowHigh, lowHigh, highLow, highLow), arrayOf(lowHigh, lowHigh, highPass, highPass))
        val solo = m.bands.any { it.solo }
        val most = DoubleArray(3) { i -> m.bands[i].let { if (it.mute || solo && !it.solo) 0.0 else 10.0.pow(it.makeupDb / 20) } }
        val least = DoubleArray(3) { i -> m.bands[i].let { if (it.ratio == 1.0) most[i] else most[i] * 10.0.pow(-it.rangeDb / 20) } }
        val h = DoubleArray(2)
        return { w, out ->
            for (i in 0..2) {
                response(banks[i], w, h)
                val gain = 1 - wet + wet * (most[i] + least[i]) / 2; val swing = wet * (most[i] - least[i]) / 2 * hypot(h[0], h[1])
                for (channel in 0..1) { out.c[channel * 6] += h[0] * gain; out.c[channel * 6 + 1] += h[1] * gain; out.r[channel * 3] += swing }
            }
        }
    }

    private fun loudness(l: RackLoudness, rate: Int): (Double, Spread) -> Unit {
        val steps = if (l.curve == RackLoudnessCurve.ISO_226) EqualLoudness.bank(l, rate).let { bank -> Array(16) { bank[it * 4] } } else Array(9) { val amount = l.strength * it / 8
            arrayOf(PrecisionDspCoeffBuilder.band(1, 100.0, l.bassCapDb * amount, sqrt(.5), rate),
                PrecisionDspCoeffBuilder.band(2, min(5000.0, rate * .3), l.trebleCapDb * amount, sqrt(.5), rate)) }
        return { w, out -> out.filters(steps, w, 1.0) }
    }

    private fun dynamics(e: RackDynamicsEffect, rate: Int): (Double, Spread) -> Unit {
        val d = e.dynamics; val makeup = 10.0.pow(d.makeupDb / 20)
        val least = if (e.mode == RackDynamicsMode.GATE) 0.0 else if (d.ratio == 1.0) 1.0 else 10.0.pow(-d.rangeDb / 20)
        val crossover = tan(PI * min(e.frequencyHz, rate * .45) / rate)
        val h = DoubleArray(2)
        return { w, out -> when {
            d.mute -> Unit
            e.mode != RackDynamicsMode.DEESSER -> if (d.solo) out.direct(1.0, 1.0) else out.between(least * makeup, makeup)
            else -> {
                onePole(w, (1 - crossover) / (1 + crossover), 1 / (1 + crossover), h)
                val re = 1 + (least - 1) * h[0]; val im = (least - 1) * h[1]
                if (d.solo) out.around(h[0], h[1], 0.0, hypot(h[0], h[1]), 1.0)
                else out.around((1 + re) / 2, im / 2, hypot(re - 1, im) / 2, max(1.0, hypot(re, im)), makeup)
            }
        } }
    }

    private fun tone(t: RackTone, rate: Int): (Double, Spread) -> Unit {
        val drive = 10.0.pow(t.driveDb / 20)
        val bass = arrayOf(PrecisionDspCoeffBuilder.band(1, t.frequencyHz.coerceIn(30.0, min(300.0, rate * .4)), t.driveDb * t.amount * .5, sqrt(.5), rate))
        val high = arrayOf(filter(FilterType.HIGH_PASS, min(t.frequencyHz, rate * .45), rate))
        val h = DoubleArray(2)
        return { w, out -> when {
            t.amount == 0.0 || t.driveDb == 0.0 -> out.direct(1.0, 1.0)
            t.mode == RackToneMode.BASS -> out.filters(arrayOf(bass), w, 1.0)
            t.mode == RackToneMode.EXCITER -> {
                response(high, w, h)
                val share = t.amount * (drive - 1) / (drive + 1) / 2
                out.direct(1.0, 1.0)
                for (channel in 0..1) { out.c[channel * 6] += h[0] * share; out.c[channel * 6 + 1] += h[1] * share; out.r[channel * 3] = share * hypot(h[0], h[1]) }
            }
            // a tube bends one side more, so its wave can stand higher once the middle is back at zero
            else -> out.between(1 - t.amount, 1 - t.amount + t.amount * if (t.mode == RackToneMode.TUBE) TUBE_PEAK else 1.0)
        } }
    }

    private fun space(s: RackSpace, rate: Int): (Double, Spread) -> Unit {
        val damp = exp(-2 * PI * min(s.dampingHz, rate * .45) / rate)
        val h = DoubleArray(2)
        return { w, out ->
            if (s.mode == RackSpaceMode.REVERB) out.r.fill(REVERB_PEAK / 2) else {
                val back = s.feedback * (1 - damp) / sqrt(1 + damp * damp - 2 * damp * cos(w))
                if (s.mode == RackSpaceMode.DELAY) out.anyPhase(1 / (1 - back))
                else for (i in 0..3) out.r[i] = (if (i == 0 || i == 3) 1.0 else back) / (1 - back * back)
            }
        }
    }

    private fun filter(type: FilterType, hz: Double, rate: Int) = PrecisionDspCoeffBuilder.band(type.code, hz, 0.0, sqrt(.5), rate)

    /** gain (1 - 1/z) / (1 - pole/z). */
    private fun onePole(w: Double, pole: Double, gain: Double, out: DoubleArray) {
        val nr = 1 - cos(w); val ni = sin(w); val dr = 1 - pole * cos(w); val di = pole * sin(w)
        val scale = gain / (dr * dr + di * di)
        out[0] = scale * (nr * dr + ni * di); out[1] = scale * (ni * dr - nr * di)
    }

    private fun response(bank: Array<BiquadCoefficients>, w: Double, out: DoubleArray) {
        val cos1 = cos(w); val sin1 = -sin(w); val cos2 = cos(2 * w); val sin2 = -sin(2 * w)
        var re = 1.0; var im = 0.0
        for (c in bank) {
            if (c === BiquadCoefficients.IDENTITY) continue
            val nr = c.b0 + c.b1 * cos1 + c.b2 * cos2
            val ni = c.b1 * sin1 + c.b2 * sin2
            val dr = 1 + c.a1 * cos1 + c.a2 * cos2
            val di = c.a1 * sin1 + c.a2 * sin2
            val denominator = dr * dr + di * di
            val hr = (nr * dr + ni * di) / denominator
            val hi = (ni * dr - nr * di) / denominator
            val next = re * hr - im * hi
            im = re * hi + im * hr; re = next
        }
        out[0] = re; out[1] = im
    }

    /** from each input to each output: a complex gain [c], how far off it can be [r], and what both are scaled by. */
    private class Spread {
        val c = DoubleArray(8); val r = DoubleArray(4); var log = 0.0
        private val h = DoubleArray(2)
        fun clear() { c.fill(0.0); r.fill(0.0); log = 0.0 }
        fun set(from: Spread) { from.c.copyInto(c); from.r.copyInto(r); log = from.log }
        fun size(i: Int) = sqrt(c[i * 2] * c[i * 2] + c[i * 2 + 1] * c[i * 2 + 1])
        fun direct(left: Double, right: Double) { c[0] = left; c[6] = right }
        fun anyPhase(gain: Double) { r[0] = gain; r[3] = gain }
        fun between(least: Double, most: Double) { direct((least + most) / 2, (least + most) / 2); anyPhase((most - least) / 2) }
        /** followed by a gain from nothing to one. */
        fun halve() { for (i in 0..3) { r[i] = r[i] + size(i) / 2; c[i * 2] /= 2; c[i * 2 + 1] /= 2 } }
        /** a filter that moves between its first and its last setting. */
        fun filters(steps: Array<Array<BiquadCoefficients>>, w: Double, gain: Double) {
            response(steps.first(), w, h); val firstRe = h[0]; val firstIm = h[1]
            response(steps.last(), w, h)
            val re = (firstRe + h[0]) / 2; val im = (firstIm + h[1]) / 2
            var radius = hypot(h[0] - re, h[1] - im); var most = max(hypot(firstRe, firstIm), hypot(h[0], h[1]))
            for (i in 1 until steps.size - 1) {
                response(steps[i], w, h); radius = max(radius, hypot(h[0] - re, h[1] - im)); most = max(most, hypot(h[0], h[1]))
            }
            around(re, im, radius, most, gain)
        }
        /** either the circle around the middle or, where that would reach past [most], the one around zero. */
        fun around(re: Double, im: Double, radius: Double, most: Double, gain: Double) {
            val tight = hypot(re, im) + radius <= most * (1 + 1e-9)
            for (channel in 0..1) {
                c[channel * 6] = if (tight) re * gain else 0.0; c[channel * 6 + 1] = if (tight) im * gain else 0.0
                r[channel * 3] = (if (tight) radius else most) * gain
            }
        }
        fun blend(wet: Double, channel: RackEqChannel) {
            for (i in 0..3) { r[i] *= wet; c[i * 2] *= wet; c[i * 2 + 1] *= wet }
            // a side that the stage leaves alone is one already
            if (channel == RackEqChannel.RIGHT) c[0] = 1.0 else c[0] += 1 - wet
            if (channel == RackEqChannel.LEFT) c[6] = 1.0 else c[6] += 1 - wet
        }
        fun through(stage: Spread, input: Spread) {
            for (row in 0..1) for (column in 0..1) {
                var re = 0.0; var im = 0.0; var radius = 0.0
                for (k in 0..1) {
                    val a = row * 2 + k; val b = k * 2 + column
                    re += stage.c[a * 2] * input.c[b * 2] - stage.c[a * 2 + 1] * input.c[b * 2 + 1]
                    im += stage.c[a * 2] * input.c[b * 2 + 1] + stage.c[a * 2 + 1] * input.c[b * 2]
                    radius += stage.size(a) * input.r[b] + stage.r[a] * (input.size(b) + input.r[b])
                }
                val i = row * 2 + column
                c[i * 2] = re; c[i * 2 + 1] = im; r[i] = radius
            }
            log = input.log; settle()
        }
        // many stages in a row can go past what a number holds
        private fun settle() {
            var most = 0.0
            for (i in 0..3) most = max(most, size(i) + r[i])
            if (most == 0.0) { clear(); log = Double.NEGATIVE_INFINITY; return }
            if (!most.isFinite()) { clear(); direct(1.0, 1.0); log = Double.POSITIVE_INFINITY; return }
            for (i in c.indices) c[i] /= most
            for (i in r.indices) r[i] /= most
            log += ln(most)
        }
        fun collect(edges: List<RackInput>, sources: IntArray, input: Spread, fields: Array<Spread>) {
            var top = Double.NEGATIVE_INFINITY
            for (source in sources) top = max(top, (if (source < 0) input else fields[source]).log)
            clear(); log = top
            if (top.isInfinite()) { if (top > 0) direct(1.0, 1.0); return }
            for (e in edges.indices) {
                val from = if (sources[e] < 0) input else fields[sources[e]]
                val scale = exp(from.log - top) * 10.0.pow(edges[e].gainDb / 20)
                val m = MATRICES[edges[e].channel.ordinal]
                for (row in 0..1) for (column in 0..1) for (k in 0..1) {
                    val gain = m[row * 2 + k] * scale; val a = row * 2 + column; val b = k * 2 + column
                    c[a * 2] += gain * from.c[b * 2]; c[a * 2 + 1] += gain * from.c[b * 2 + 1]; r[a] += abs(gain) * from.r[b]
                }
            }
        }
        fun level(): Double = log + ln(max(size(0) + r[0] + size(1) + r[1], size(2) + r[2] + size(3) + r[3]))
    }

    private val MATRICES = RackChannel.entries.map { when (it) {
        RackChannel.STEREO -> doubleArrayOf(1.0, 0.0, 0.0, 1.0)
        RackChannel.LEFT -> doubleArrayOf(1.0, 0.0, 0.0, 0.0)
        RackChannel.RIGHT -> doubleArrayOf(0.0, 0.0, 0.0, 1.0)
        RackChannel.MID -> doubleArrayOf(.5, .5, .5, .5)
        RackChannel.SIDE -> doubleArrayOf(.5, -.5, -.5, .5)
        RackChannel.ENCODE_MS -> doubleArrayOf(.5, .5, .5, -.5)
        RackChannel.DECODE_MS -> doubleArrayOf(1.0, 1.0, 1.0, -1.0)
    } }

    // the reverb is made equally loud for every setting, so this allows for its peaks instead of the worst comb there is
    private const val REVERB_PEAK = 1.9952623149688795
    private const val TUBE_PEAK = 1.41
}
