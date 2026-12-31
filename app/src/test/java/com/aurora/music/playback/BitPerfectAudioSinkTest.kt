package com.aurora.music.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class BitPerfectAudioSinkTest {
    private var now = 0L
    private var wanted = true
    private var depth = C.ENCODING_PCM_24BIT
    private val output = FakeOutput()
    private val normal = Normal()
    private val sink = BitPerfectAudioSink(normal.sink, output, { wanted }, { depth }, nanos = { now })

    @Test fun samplesOfAFileArriveBitForBitWhateverTheDecoderMadeOfThem() {
        val values = intArrayOf(-8_388_608, 8_388_607, 1, -1, 0, 4_660, -4_660, 5_592_405)
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(values.map { it / 8_388_608f }), 0, 1))
        assertEquals(MixerFormat(48_000, C.ENCODING_PCM_24BIT, 12), sink.format)
        assertEquals(24, sink.carriedBits)
        assertArrayEquals(bytes24(values), output.track.written())
        assertEquals("nothing of it went the normal way", 0, normal.bytes)
        sink.reset()

        depth = Format.NO_VALUE
        sink.configure(format(C.ENCODING_PCM_24BIT), 0, null)
        assertTrue(sink.handleBuffer(ByteBuffer.wrap(bytes24(values)), 0, 1))
        assertArrayEquals(bytes24(values), output.track.written())
    }

    @Test fun aWiderTrackOnlyAddsZeros() {
        output.formats = listOf(MixerFormat(48_000, C.ENCODING_PCM_32BIT, 12))
        depth = C.ENCODING_PCM_16BIT
        sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN).putShort(-32_768).putShort(12_345).apply { flip() }
        assertTrue(sink.handleBuffer(input, 0, 1))
        val written = ByteBuffer.wrap(output.track.written()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(-32_768 shl 16, 12_345 shl 16), listOf(written.int, written.int))
    }

    @Test fun samplesTheDecoderShortenedAreNotCalledUntouched() {
        sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
        assertNotNull(sink.format)
        assertNull(sink.carriedBits)
        // so a decoder is asked for float
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT)))
        wanted = false
        assertEquals(0, sink.getFormatSupport(format(C.ENCODING_PCM_FLOAT)))
    }

    @Test fun whatDoesNotFitPlaysTheNormalWayWithAReason() {
        sink.configure(format(C.ENCODING_PCM_FLOAT, 44_100), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        assertNull(sink.format)
        assertTrue(sink.reason!!.contains("44100"))
        assertEquals(80, normal.bytes)
        assertEquals(0, output.opened)
    }

    @Test fun aRefusedTrackFallsBackWithoutLosingASample() {
        output.refuse = true
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 7_000, 1))
        assertNull(sink.format)
        assertNotNull(sink.reason)
        assertEquals(80, normal.bytes)
        assertEquals(7_000L, normal.timeUs)
        assertEquals("the mixer is given back", 1, output.left)
        // the same format isn't tried with every song, only once something changed
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertNull(sink.format)
        output.refuse = false
        sink.renegotiate()
        normal.ended = true
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 8_000, 1))
        assertNotNull(sink.format)
    }

    @Test fun switchingItOnWaitsForTheEndOfTheOldPathAndOffForTheTrack() {
        wanted = false
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        sink.play()
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        assertNull(sink.reason)
        wanted = true
        sink.renegotiate()
        val next = floats(List(20) { .2f })
        assertFalse("the normal path still plays", sink.handleBuffer(next, 208, 1))
        normal.ended = true
        assertTrue(sink.handleBuffer(next, 208, 1))
        assertEquals("its track is gone before the mixer changes", listOf("reset", "open"), (normal.log + output.log).filter { it != "leave" })
        assertEquals(10 * 6, output.track.written().size)

        wanted = false
        sink.renegotiate()
        val last = floats(List(20) { .3f })
        assertFalse(sink.handleBuffer(last, 416, 1))
        assertTrue(output.track.stopped)
        now += 1_000_000_000
        val before = normal.bytes
        assertTrue(sink.handleBuffer(last, 416, 1))
        assertTrue(output.track.released)
        assertEquals(before + 80, normal.bytes)
        assertEquals(416L, normal.timeUs)
    }

    @Test fun switchingItOnTakesTheDepthOfTheSongThatPlays() {
        wanted = false
        depth = C.ENCODING_PCM_16BIT
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        // the next song joined without a configure
        depth = C.ENCODING_PCM_24BIT
        wanted = true
        sink.renegotiate()
        normal.ended = true
        val values = intArrayOf(1, -1, 4_661, 8_388_607)
        assertTrue(sink.handleBuffer(floats(values.map { it / 8_388_608f }), 208, 1))
        assertEquals(C.ENCODING_PCM_24BIT, sink.format?.encoding)
        assertEquals(24, sink.carriedBits)
        assertArrayEquals(bytes24(values), output.track.written())
    }

    @Test fun theOldPathStartsAfreshWhenItWasEndedForNothing() {
        wanted = false
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        sink.play()
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        wanted = true
        sink.renegotiate()
        val next = floats(List(20) { .2f })
        assertFalse(sink.handleBuffer(next, 208, 1))
        // switched off again, and then a song the mixer can't take, while the old path still ends
        wanted = false
        sink.renegotiate()
        assertFalse(sink.handleBuffer(next, 208, 1))
        wanted = true
        sink.configure(format(C.ENCODING_PCM_FLOAT, 44_100), 0, null)
        assertEquals("the ending path isn't given another song", listOf("configure"), normal.calls)
        normal.ended = true
        assertTrue(sink.handleBuffer(next, 208, 1))
        assertNull(sink.format)
        assertEquals("its stopped track is gone before it plays on", listOf("configure", "flush", "configure"), normal.calls)
        assertEquals(160, normal.bytes)
        assertEquals(208L, normal.timeUs)
    }

    @Test fun songsOfTheSameFormatShareATrackAndAnotherOneOpensAnew() {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        sink.play()
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 208, 1))
        assertEquals(1, output.opened)
        depth = C.ENCODING_PCM_16BIT
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        val next = floats(List(20) { .5f })
        assertFalse(sink.handleBuffer(next, 416, 1))
        now += 1_000_000_000
        assertTrue(sink.handleBuffer(next, 416, 1))
        assertEquals(2, output.opened)
        assertEquals(C.ENCODING_PCM_16BIT, sink.format?.encoding)
        assertEquals(10 * 4, output.track.written().size)
    }

    @Test fun aFullTrackTakesTheRestLater() {
        output.room = 7
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        val values = List(6_000) { it - 3_000 }
        val input = floats(values.map { it / 8_388_608f })
        var calls = 0
        while (!sink.handleBuffer(input, 0, 1)) { output.track.space = 1_001; assertTrue(calls++ < 1_000) }
        assertArrayEquals(bytes24(values.toIntArray()), output.track.written())
    }

    @Test fun thePositionFollowsTheTrackAndTheEndIsHeard() {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
        sink.play()
        assertTrue(sink.handleBuffer(floats(List(96_000) { 0f }), 5_000_000, 1))
        output.track.played = 24_000
        assertEquals(5_500_000L, sink.getCurrentPositionUs(false))
        output.track.played = 12_000
        assertEquals("never back", 5_500_000L, sink.getCurrentPositionUs(false))
        assertTrue(sink.hasPendingData())
        sink.playToEndOfStream()
        assertFalse(sink.isEnded)
        now += 400_000_000
        sink.playToEndOfStream()
        assertFalse(sink.isEnded)
        now += 200_000_000
        assertTrue(sink.isEnded)
        assertEquals(6_000_000L, sink.getCurrentPositionUs(true))
    }

    @Test fun aLostTrackIsOpenedOnceMore() {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        output.track.gone = true
        assertTrue(sink.handleBuffer(floats(List(4_800) { .1f }), 208, 1))
        assertEquals(2, output.opened)
        assertNotNull(sink.format)
        output.track.gone = true
        output.nextGone = true
        assertTrue(sink.handleBuffer(floats(List(4_800) { .1f }), 50_208, 1))
        assertNull("a second one that takes nothing ends it", sink.format)
        assertTrue(normal.bytes > 0)
    }

    @Test fun volumeOnlyMutesAndSpeedDoesNotApply() {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        sink.setVolume(.2f)
        assertFalse(output.track.muted)
        sink.setVolume(0f)
        assertTrue(output.track.muted)
        assertEquals(PlaybackParameters.DEFAULT, sink.getPlaybackParameters())
        sink.setPlaybackParameters(PlaybackParameters(1.5f, 1.2f))
        assertEquals(1f, sink.getPlaybackParameters().speed, 1e-6f)
        assertEquals(1f, sink.getPlaybackParameters().pitch, 0f)
        assertEquals(PlaybackParameters(1.5f, 1.2f), sink.askedParameters)
    }

    @Test fun theSpeedIsKeptForASongOnTheNormalPath() {
        sink.setPlaybackParameters(PlaybackParameters(1.5f))
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        // after a skip the player sets what it was told before, also when the decoder changed and the sink was reset
        val told = sink.getPlaybackParameters()
        sink.setPlaybackParameters(told)
        sink.reset()
        sink.setPlaybackParameters(told)
        sink.configure(format(C.ENCODING_PCM_FLOAT, 44_100), 0, null)
        assertNull(sink.format)
        assertEquals(PlaybackParameters(1.5f), sink.getPlaybackParameters())

        // exoplayer ignores a request for what it has already, so 1.0 has to differ from what it was told
        assertFalse(told == PlaybackParameters.DEFAULT)
        sink.reset()
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
        assertEquals(PlaybackParameters.DEFAULT, sink.getPlaybackParameters())
        assertEquals(PlaybackParameters.DEFAULT, sink.askedParameters)
    }

    @Test fun aSeekStartsAFreshTrackAndResetGivesTheMixerBack() {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 0, 1))
        val first = output.track
        sink.flush()
        assertTrue(first.released)
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, sink.getCurrentPositionUs(false))
        assertTrue(sink.handleBuffer(floats(List(20) { .1f }), 9_000_000, 1))
        assertEquals(9_000_000L, sink.getCurrentPositionUs(false))
        assertEquals(0, output.left)
        sink.reset()
        assertNull(sink.format)
        assertEquals(1, output.left)
    }

    @Test fun anAlarmStaysOnTheNormalPath() {
        sink.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build())
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null)
        assertNull(sink.format)
        assertNotNull(sink.reason)
    }

    private fun format(encoding: Int, rate: Int = 48_000) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(rate).setChannelCount(2).setPcmEncoding(encoding).build()

    private fun floats(values: List<Float>): ByteBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach(::putFloat); flip() }

    private fun bytes24(values: IntArray) = ByteArray(values.size * 3) { (values[it / 3] shr (it % 3 * 8)).toByte() }

    private class FakeOutput : BitPerfectOutput {
        var formats = listOf(MixerFormat(48_000, C.ENCODING_PCM_16BIT, 12), MixerFormat(48_000, C.ENCODING_PCM_24BIT, 12))
        var refuse = false
        var nextGone = false
        var room = Int.MAX_VALUE
        var opened = 0
        var left = 0
        val log = mutableListOf<String>()
        lateinit var track: FakeTrack

        override fun choose(rate: Int, channels: Int, fileEncoding: Int) = BitPerfectMixerChoice.forFile(formats, rate, channels, fileEncoding)
        override fun open(format: MixerFormat): BitPerfectTrack {
            check(!refuse)
            opened++
            log += "open"
            return FakeTrack(room).also { it.gone = nextGone; track = it }
        }
        override fun leave() { left++; log += "leave" }
    }

    private class FakeTrack(var space: Int) : BitPerfectTrack {
        private val data = ByteArrayOutputStream()
        var gone = false
        var stopped = false
        var released = false
        var muted = false
        var played = 0L
        override val bufferBytes = 48_000
        override val underruns = 0
        fun written(): ByteArray = data.toByteArray()

        override fun write(data: ByteBuffer): Int {
            if (gone) return -6
            val bytes = ByteArray(minOf(space, data.remaining())).also(data::get)
            space -= bytes.size
            this.data.write(bytes)
            return bytes.size
        }
        override fun play() = Unit
        override fun pause() = Unit
        override fun stop() { stopped = true }
        override fun mute(muted: Boolean) { this.muted = muted }
        override fun playedFrames() = played
        override fun release() { released = true }
    }

    private class Normal {
        var bytes = 0
        var timeUs = -1L
        var ended = false
        var parameters = PlaybackParameters.DEFAULT
        val log = mutableListOf<String>()
        val calls = mutableListOf<String>()
        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "handleBuffer" -> { val input = args[0] as ByteBuffer; bytes += input.remaining(); timeUs = args[1] as Long; input.position(input.limit()); true }
                "reset" -> { log += "reset"; null }
                "configure", "flush" -> { calls += method.name; null }
                "isEnded" -> ended
                "getPlaybackParameters" -> parameters
                "setPlaybackParameters" -> { parameters = args[0] as PlaybackParameters; null }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        } as AudioSink
    }
}
