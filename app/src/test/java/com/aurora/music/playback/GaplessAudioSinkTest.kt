package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.GainTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class GaplessAudioSinkTest {
    private data class Call(val timeUs: Long, val bytes: Int)
    private val calls = mutableListOf<Call>()
    private var refuse = 0

    // reads all of a block and still says no while what it made of it finds no room, as PrecisionAudioSink does
    private val inner = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
        when (method.name) {
            "handleBuffer" -> {
                val input = arguments[0] as ByteBuffer
                calls += Call(arguments[1] as Long, input.remaining())
                input.position(input.limit())
                refuse-- <= 0
            }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        }
    } as AudioSink

    private fun format(rate: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).setSampleRate(rate).build()

    private fun GaplessAudioSink.feed(input: ByteBuffer, timeUs: Long) {
        repeat(1_000) { if (handleBuffer(input, timeUs, 1)) return }
        throw AssertionError("the sink must go on")
    }

    @Test fun aBlockThatWasReadButNotTakenIsOfferedAgainBeforeTheNext() {
        val sink = GaplessAudioSink(inner, { 0 })
        sink.configure(format(48_000), 0, null)
        refuse = 2
        sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 0)
        assertTrue("${calls.take(4)}", calls[0].bytes > 0)
        // empty by now, but only the same block again tells the sink below where the next one starts
        assertEquals(listOf(Call(calls[0].timeUs, 0), Call(calls[0].timeUs, 0)), calls.subList(1, 3))
        var frames = 0L
        for (block in calls.filter { it.bytes > 0 }) { assertEquals(frames * 1_000_000 / 48_000, block.timeUs); frames += block.bytes / 4 }
    }

    @Test fun anotherFormatWaitsForTheBlockThatWasNotTaken() {
        val sink = GaplessAudioSink(inner, { 0 })
        sink.configure(format(48_000), 0, null)
        refuse = 1
        assertTrue(!sink.handleBuffer(ByteBuffer.allocateDirect(48_000 * 4), 0, 1))
        val refused = calls.last()
        sink.configure(format(96_000), 0, null)
        sink.feed(ByteBuffer.allocateDirect(96_000 * 4), 1_000_000)
        assertEquals(Call(refused.timeUs, 0), calls[calls.indexOf(refused) + 1])
    }

    @Test fun everySongStartsAtItsOwnLevelToTheFrame() {
        val policy = GainPolicy(GainPolicy.TRACK)
        var current = policy
        val levels = StreamLevels { current }
        val changes = mutableListOf<String>()
        val sink = GaplessAudioSink(inner, { 0 }, levels = levels) { gain, start ->
            changes += "${calls.sumOf { it.bytes } / 4} ${"%.2f".format(java.util.Locale.ROOT, gain)} $start"
        }
        levels.start(0) { GainTags(-6f) }
        levels.add(1_000_000) { GainTags(-12f) }
        sink.configure(format(48_000), 0, null)
        sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 0)
        sink.handleDiscontinuity()
        sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 1_000_000)
        current = policy.copy(preampDb = -6f)
        sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 2_000_000)
        sink.playToEndOfStream()
        assertEquals(listOf("0 0.50 true", "48000 0.25 true"), changes.take(2))
        assertEquals("${changes}", 3, changes.size)
        assertTrue(changes[2].endsWith("0.13 false"))
        assertEquals(144_000, calls.sumOf { it.bytes } / 4)
    }

    @Test fun anotherSongIsAnnouncedAtItsFirstFrameAndASeekIsNone() {
        for (inert in listOf(false, true)) {
            calls.clear()
            val levels = StreamLevels { GainPolicy(GainPolicy.OFF) }
            val starts = mutableListOf<Int>()
            val sink = GaplessAudioSink(inner, { 0 }, inert = inert, levels = levels, onSong = { starts += calls.sumOf { it.bytes } / 4 })
            levels.start(0, 7) { null }
            levels.add(1_000_000, 8) { null }
            sink.configure(format(48_000), 0, null)
            sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 0)
            sink.handleDiscontinuity()
            sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 1_000_000)
            sink.flush()
            levels.start(1_500_000, 8) { null }
            sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 1_500_000)
            assertEquals("$inert", listOf(0, 48_000), starts)
        }
    }

    @Test fun aSkipIsToldBeforeTheOtherSongSoundsAndASeekIsNot() {
        for (inert in listOf(false, true)) {
            val levels = StreamLevels { GainPolicy(GainPolicy.OFF) }
            val sink = GaplessAudioSink(inner, { 0 }, inert = inert, levels = levels)
            levels.start(0, 7) { null }
            levels.add(1_000_000, 8) { null }
            sink.configure(format(48_000), 0, null)
            sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 0)
            var skips = 0
            levels.onSkip = { skips++ }
            sink.flush()
            levels.start(500_000, 7) { null }
            sink.feed(ByteBuffer.allocateDirect(24_000 * 4), 500_000)
            assertEquals("$inert", 0, skips)
            sink.flush()
            levels.start(0, 9) { null }
            assertEquals("$inert", 1, skips)
        }
    }

    @Test fun audioThatPassesAsItIsStillTellsItsLevel() {
        for (inert in listOf(true, false)) {
            val levels = StreamLevels { GainPolicy(GainPolicy.TRACK) }
            val changes = mutableListOf<String>()
            val sink = GaplessAudioSink(inner, { 0 }, inert = inert, levels = levels) { gain, start -> changes += "${"%.2f".format(java.util.Locale.ROOT, gain)} $start" }
            levels.start(0) { GainTags(-6f) }
            levels.add(1_000_000) { GainTags(-12f) }
            val format = if (inert) format(48_000) else format(48_000).buildUpon().setPcmEncoding(C.ENCODING_PCM_8BIT).build()
            sink.configure(format, 0, null)
            repeat(2) { sink.feed(ByteBuffer.allocateDirect(4_800), it * 100_000L) }
            sink.handleDiscontinuity()
            sink.feed(ByteBuffer.allocateDirect(4_800), 1_000_000)
            assertEquals(listOf("0.50 true", "0.25 true"), changes)
        }
    }

    @Test fun surroundIsFoldedUnlessTheOutputTakesIt() {
        var room = false
        val formats = mutableListOf<Format>()
        val samples = mutableListOf<Double>()
        val told = mutableListOf<Pair<Int, Boolean>>()
        val gains = mutableListOf<Double>()
        val output = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
            when (method.name) {
                "configure" -> { formats += arguments[0] as Format; samples.clear(); null }
                "handleBuffer" -> {
                    val input = arguments[0] as ByteBuffer
                    while (input.hasRemaining()) samples += if (formats.last().pcmEncoding == C.ENCODING_PCM_FLOAT) input.float.toDouble() else input.short / 32_768.0
                    true
                }
                "getFormatSupport" -> if ((arguments[0] as Format).channelCount == 2) 2 else 0
                else -> if (method.returnType == java.lang.Boolean.TYPE) false else null
            }
        } as AudioSink
        val levels = StreamLevels { GainPolicy(GainPolicy.TRACK) }.apply { start(0) { GainTags(-6.0206f) } }
        val sink = GaplessAudioSink(output, { 0 }, levels = levels, keepsSurround = { room },
            onSource = { format, _, downmix -> told += format.channelCount to (downmix != null) }) { gain, _ -> gains += gain }
        val surround = format(48_000).buildUpon().setChannelCount(6).build()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(surround))
        // only the centre and the bass sound
        fun block() = ByteBuffer.allocateDirect(4_800 * 12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .apply { repeat(4_800) { frame -> putShort(frame * 12 + 4, 16_384); putShort(frame * 12 + 6, 30_000) } }
        sink.configure(surround, 0, null)
        sink.feed(block(), 0)
        assertEquals(2, formats.last().channelCount)
        assertEquals(C.ENCODING_PCM_FLOAT, formats.last().pcmEncoding)
        assertEquals("the processors behind it apply the level", listOf(.5), gains.map { Math.round(it * 1_000) / 1_000.0 })
        assertTrue(samples.isNotEmpty() && samples.all { kotlin.math.abs(it - .5 * .5) < 1e-4 })
        room = true
        sink.feed(block(), 100_000)
        assertEquals(6, formats.last().channelCount)
        assertEquals("nothing behind it does that for six channels", .25, samples[2], 1e-3)
        assertEquals(listOf(6 to true, 6 to false), told)
    }

    /** Keeps what comes out as floats, each block with its time. [refusals] of every handful of blocks are said no to after they were read. */
    private class Output(val refusals: Int = 0) {
        val formats = mutableListOf<Format>()
        val frames = mutableListOf<DoubleArray>()
        val timesUs = mutableListOf<Long>()
        var positionUs = 0L
        var open = false
        private var asked = 0
        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
            when (method.name) {
                "configure" -> { formats += arguments[0] as Format; null }
                "handleBuffer" -> {
                    val input = arguments[0] as ByteBuffer
                    val format = formats.last()
                    if (input.hasRemaining()) timesUs += arguments[1] as Long
                    while (input.hasRemaining()) frames += DoubleArray(format.channelCount) { if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) input.float.toDouble() else input.short / 32_768.0 }
                    open || refusals == 0 || ++asked % (refusals + 1) == 0
                }
                "getCurrentPositionUs" -> positionUs
                "isEnded" -> true
                else -> if (method.returnType == java.lang.Boolean.TYPE) false else null
            }
        } as AudioSink
    }

    private fun GaplessAudioSink.end() { repeat(1_000) { playToEndOfStream(); if (isEnded) return }; throw AssertionError("it must end") }

    private fun surround(rate: Int) = format(rate).buildUpon().setChannelCount(6).build()
    // a ramp in the left channel names every frame, the rest is silent
    private fun surroundBlock(from: Int, frames: Int): ByteBuffer = ByteBuffer.allocateDirect(frames * 12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .apply { repeat(frames) { putShort(it * 12, ((from + it) % 20_000 + 1).toShort()) } }
    private fun ramp(frame: Int, gain: Double = kotlin.math.sqrt(.5)) = (frame % 20_000 + 1) / 32_768.0 * gain

    @Test fun aFoldedAlbumPlaysOnFrameForFrame() {
        for (rate in listOf(44_100, 48_000, 176_400, 192_000)) for (refusals in listOf(0, 2)) {
            val output = Output(refusals)
            val levels = StreamLevels { GainPolicy(GainPolicy.TRACK) }
            val starts = mutableListOf<Int>()
            val sink = GaplessAudioSink(output.sink, { 0 }, levels = levels) { _, start -> if (start) starts += output.frames.size }
            val first = rate / 10 + 77
            levels.start(0, 1) { GainTags(-6f) }
            levels.add(first * 1_000_000L / rate, 2) { GainTags(-12f) }
            sink.configure(surround(rate), 0, null)
            sink.feed(surroundBlock(0, first), 0)
            sink.handleDiscontinuity()
            sink.feed(surroundBlock(first, 9_000), first * 1_000_000L / rate)
            sink.end()
            assertEquals("$rate $refusals", first + 9_000, output.frames.size)
            for (i in output.frames.indices) assertEquals("$rate frame $i", ramp(i), output.frames[i][0], 1e-6)
            assertEquals("each song starts at its own level to the frame", listOf(0, first), starts)
            assertEquals(1, output.formats.size)
        }
    }

    @Test fun aFoldedSongEndsBeforeAnotherFormatAndASeekLeavesNothingBehind() {
        val output = Output(1)
        val sink = GaplessAudioSink(output.sink, { 0 })
        sink.configure(surround(48_000), 0, null)
        sink.feed(surroundBlock(0, 5_000), 0)
        sink.configure(format(48_000), 0, null)
        sink.feed(ByteBuffer.allocateDirect(400 * 4), 5_000 * 1_000_000L / 48_000)
        sink.end()
        assertEquals(5_400, output.frames.size)
        assertEquals(ramp(4_999), output.frames[4_999][0], 1e-6)
        assertEquals(0.0, output.frames[5_000][0], 0.0)
        sink.configure(surround(48_000), 0, null)
        sink.feed(surroundBlock(0, 5_000), 0)
        sink.flush(); output.frames.clear()
        sink.feed(surroundBlock(10_000, 50), 1_000_000)
        sink.end()
        assertEquals(50, output.frames.size)
        for (i in 0 until 50) assertEquals(ramp(10_000 + i), output.frames[i][0], 1e-6)
    }

    @Test fun anotherOutputInTheMiddleOfASongLosesNoFrameAndNoTime() {
        for (refusals in listOf(0, 3)) {
            var room = false
            val output = Output(refusals)
            val levels = StreamLevels { GainPolicy(GainPolicy.TRACK) }.apply { start(2_000_000, 1) { GainTags(6.0206f, trackPeak = .2f) } }
            val songs = mutableListOf<Int>()
            val sink = GaplessAudioSink(output.sink, { 0 }, levels = levels, keepsSurround = { room }, onSong = { songs += output.frames.size })
            sink.configure(surround(48_000), 0, null)
            sink.feed(surroundBlock(0, 4_800), 2_000_000)
            // it changes while the sink has only taken a part of the buffer
            val second = surroundBlock(4_800, 4_800)
            if (refusals > 0) assertTrue(!sink.handleBuffer(second, 2_100_000, 1))
            room = true
            sink.feed(second, 2_100_000)
            room = false
            sink.feed(surroundBlock(9_600, 4_800), 2_200_000)
            sink.end()
            assertEquals(listOf(2, 6, 2), output.formats.map { it.channelCount })
            assertEquals(14_400, output.frames.size)
            for ((i, frame) in output.frames.withIndex())
                assertEquals("frame $i: a level that all channels can't take is left out", ramp(i, if (frame.size == 2) kotlin.math.sqrt(.5) else 1.0), frame[0], 1e-4)
            assertEquals(listOf(0), songs)
            assertEquals("no time is lost", output.timesUs.sorted(), output.timesUs)
            val base = output.timesUs.first()
            for (ms in listOf(1, 99, 150, 201, 299)) {
                output.positionUs = base + ms * 1_000L
                assertEquals("$ms ms", 2_000_000L + ms * 1_000L, sink.getCurrentPositionUs(false), 50)
            }
        }
    }

    private fun Format.delayed(delay: Int, padding: Int) = buildUpon().setEncoderDelay(delay).setEncoderPadding(padding).build()

    @Test fun anotherOutputRightAtAJoinKeepsTheNextSongInItsPlace() {
        for (first in listOf(false, true)) for (refusals in listOf(0, 2)) {
            var room = first
            val output = Output(refusals)
            val sink = GaplessAudioSink(output.sink, { 0 }, keepsSurround = { room })
            val song = surround(48_000).delayed(2_112, 600)
            sink.configure(song, 0, null)
            sink.feed(surroundBlock(0, 2_112 + 9_600 + 600), 0)
            sink.configure(song, 0, null)
            sink.handleDiscontinuity()
            room = !first
            sink.feed(surroundBlock(0, 1_000), 200_000)
            sink.feed(surroundBlock(1_000, 2_112 + 9_600 + 600 - 1_000), 200_000)
            sink.end()
            assertEquals("$first $refusals", 19_200, output.frames.size)
            for (i in 0 until 9_600) for (frame in listOf(output.frames[i], output.frames[9_600 + i]))
                assertEquals("frame $i", ramp(2_112 + i, if (frame.size == 2) kotlin.math.sqrt(.5) else 1.0), frame[0], 1e-4)
            val base = output.timesUs.first()
            for (ms in listOf(1, 199, 201, 300, 399)) {
                output.positionUs = base + ms * 1_000L
                assertEquals("$first $refusals $ms ms", ms * 1_000L, sink.getCurrentPositionUs(false), 50)
            }
        }
    }

    @Test fun surroundAboveWhatAndroidTakesIsFoldedEvenWithRoomForIt() {
        for ((rate, channels) in listOf(192_000 to 6, 352_800 to 2, 384_000 to 2)) {
            val output = Output()
            val sink = GaplessAudioSink(output.sink, { 0 }, keepsSurround = { true })
            sink.configure(surround(rate), 0, null)
            sink.feed(surroundBlock(0, 4_800), 0)
            sink.feed(surroundBlock(4_800, 4_800), 4_800_000_000L / rate)
            sink.end()
            assertEquals(listOf(channels), output.formats.map { it.channelCount })
            assertEquals(9_600, output.frames.size)
        }
    }

    @Test fun aSeekToTheStartOfASongThatIsStillWaitingKeepsItsDelay() {
        for (channels in listOf(2, 6)) for (gap in listOf(0, 1_000)) {
            val output = Output(1_000_000)
            val sink = GaplessAudioSink(output.sink, { gap })
            val song = format(48_000).buildUpon().setChannelCount(channels).build().delayed(2_112, 0)
            fun block(frames: Int) = ByteBuffer.allocateDirect(frames * channels * 2)
            sink.configure(song, 0, null)
            output.open = true
            sink.feed(block(2_112 + 9_600), 0)
            sink.configure(song, 0, null)
            sink.handleDiscontinuity()
            output.open = false
            assertTrue("it has no room", !sink.handleBuffer(block(2_112 + 9_600), 200_000, 1))
            sink.flush(); output.frames.clear(); output.timesUs.clear()
            output.open = true
            sink.feed(block(2_112 + 9_600), 200_000)
            sink.handleDiscontinuity()
            sink.feed(block(4_800), 400_000)
            sink.end()
            assertEquals("$channels $gap", 9_600 + 4_800 + gap * 48, output.frames.size)
            output.positionUs = output.timesUs.first() + 100_000
            assertEquals("$channels $gap", 300_000L, sink.getCurrentPositionUs(false), 50)
        }
    }

    // the second song starts far above full scale, which the limiter has to see coming
    @Test fun aJoinOfFoldedSongsSoundsLikeOneSong() {
        fun samples(from: Int, frames: Int): ByteBuffer = ByteBuffer.allocateDirect(frames * 12).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            for (i in from until from + frames) repeat(6) { putShort(((if (i < 9_000) 6_000 else 32_000) * kotlin.math.sin(i * .13)).toInt().toShort()) }
            flip()
        }
        fun heard(join: Int?, refusals: Int, parts: List<Int>): List<DoubleArray> {
            val output = Output(refusals)
            val sink = GaplessAudioSink(output.sink, { 0 })
            sink.configure(surround(48_000), 0, null)
            var at = 0
            for (part in parts) {
                if (at == join) sink.handleDiscontinuity()
                sink.feed(samples(at, part), at * 1_000_000L / 48_000)
                at += part
            }
            sink.end()
            return output.frames
        }
        val whole = heard(null, 0, listOf(18_000))
        assertEquals(18_000, whole.size)
        // the last one is too short to look into
        for ((parts, exact) in listOf(listOf(9_000, 9_000) to true, listOf(9_000, 300, 8_700) to true, listOf(9_000, 128, 8_872) to true, listOf(9_000, 40, 8_960) to false)) for (refusals in listOf(0, 2)) {
            val joined = heard(9_000, refusals, parts)
            assertEquals("$parts", 18_000, joined.size)
            assertTrue(joined.all { kotlin.math.abs(it[0]) <= 1.0 })
            if (exact) for (i in joined.indices) assertEquals("$parts frame $i", whole[i][0], joined[i][0], 1e-7)
        }
    }

    // the relay folds and sets the level, so the sink in front of it must not speak over it
    @Test fun aRelayThatFoldsHasTheLastWordOnTheLevel() {
        var preamp = 0f
        val levels = StreamLevels { GainPolicy(GainPolicy.TRACK, preampDb = preamp) }.apply { start(0) { GainTags(2f, trackPeak = .6f) } }
        val told = mutableListOf<Double>()
        val relay = GaplessAudioSink(Output().sink, { 0 }, levels = levels) { gain, _ -> told += gain }
        val front = GaplessAudioSink(relay, { 0 }, inert = true, relay = relay, levels = levels) { gain, _ -> told += gain }
        front.configure(surround(48_000), 0, null)
        front.feed(surroundBlock(0, 4_800), 0)
        preamp = 3f
        front.feed(surroundBlock(4_800, 4_800), 100_000)
        preamp = -12f
        front.feed(surroundBlock(9_600, 4_800), 200_000)
        assertEquals(1.0, told.first(), 1e-9)
        assertEquals(2, told.size)
        assertEquals(Math.pow(10.0, -.5), told.last(), 1e-6)
    }

    private fun assertEquals(message: String, expected: Long, actual: Long, slack: Long) =
        assertTrue("$message: $actual instead of $expected", kotlin.math.abs(expected - actual) <= slack)

    @Test fun aJoinTellsTheDepthOfTheNextFileWithoutANewFormat() {
        var counts = false
        val told = mutableListOf<Int>()
        var configured = 0
        val output = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
            when (method.name) {
                "configure" -> { configured++; null }
                "handleBuffer" -> { val input = arguments[0] as ByteBuffer; input.position(input.limit()); true }
                else -> if (method.returnType == java.lang.Boolean.TYPE) false else null
            }
        } as AudioSink
        val sink = GaplessAudioSink(output, { 0 }, depthCounts = { counts }, onSource = { _, encoding, _ -> told += encoding })
        val float = format(48_000).buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build()
        fun song(depth: Int, startUs: Long) {
            sink.handleDiscontinuity()
            sink.fileEncoding = depth
            sink.configure(float, 0, null)
            sink.feed(ByteBuffer.allocateDirect(4_800 * 8), startUs)
        }
        song(C.ENCODING_PCM_16BIT, 0)
        song(C.ENCODING_PCM_24BIT, 100_000)
        song(C.ENCODING_PCM_24BIT, 200_000)
        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT), told)
        assertEquals(1, configured)
        counts = true
        song(C.ENCODING_PCM_24BIT, 300_000)
        assertEquals("the depth it was told is the one that counts from now on", 1, configured)
        song(C.ENCODING_PCM_16BIT, 400_000)
        assertEquals(2, configured)
    }

    @Test fun aSeekFindsTheSongAgainAndUnknownOnesPlayAsTheyAre() {
        val levels = StreamLevels { GainPolicy(GainPolicy.TRACK) }
        assertNull(levels.at(5))
        levels.start(1_000_000) { GainTags(-3f) }
        levels.add(9_000_000) { null }
        assertEquals(GainTags(-3f), levels.at(4_000_000))
        assertEquals(GainTags(-3f), levels.at(1_500_000))
        assertNull(levels.at(8_990_000))
        assertEquals(1.0, levels.gain(null), 0.0)
        levels.start(500) { GainTags(-6f) }
        assertEquals(GainTags(-6f), levels.at(600))
    }
}
