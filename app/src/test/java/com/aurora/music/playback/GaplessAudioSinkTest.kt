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
        assertTrue(samples.isNotEmpty() && samples.all { kotlin.math.abs(it - .5 * .7071 / 2.4142) < 1e-4 })
        room = true
        sink.feed(block(), 100_000)
        assertEquals(6, formats.last().channelCount)
        assertEquals("nothing behind it does that for six channels", .25, samples[2], 1e-3)
        assertEquals(listOf(6 to true, 6 to false), told)
    }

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
