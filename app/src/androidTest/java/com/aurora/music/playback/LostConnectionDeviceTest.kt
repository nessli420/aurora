package com.aurora.music.playback

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.model.SpokenPart
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** A server converting a song while it sends it: no length, no ranges, and now and then a dropped connection. */
class LostConnectionDeviceTest {
    private val fixture = PrecisionPlaybackDeviceTest()
    private val audio by lazy { adts(SECONDS) }

    @Before fun setUp() = fixture.keepTargetForegroundForAudioFocus()
    @After fun tearDown() = fixture.removeFixturesAndFinishActivity()

    @Test fun aDroppedStreamGoesOnWhereItStopped() = serving({ request ->
        if (request == 1) converted().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else converted()
    }) { player, url, requests ->
        play(player, item("dropped", url, SECONDS))
        val reached = followUntil(player, SECONDS * 1_000L - 2_000)
        assertTrue("the connection dropped", requests.get() > 1)
        assertTrue("played past the drop, reached $reached", reached >= SECONDS * 1_000L - 2_000)
    }

    @Test fun aStreamWithoutALengthHasOneSeeksAndEndsOnTime() = serving({ converted() }) { player, url, _ ->
        // the library's length is two seconds off
        play(player, item("seek", url, SECONDS + 2))
        fixture.main { assertFalse(player.isCurrentMediaItemLive); assertTrue(player.isCurrentMediaItemSeekable) }
        fixture.await("the real length replaces the library's", player) { fixture.main { abs(player.duration - SECONDS * 1_000L) < 150 } }
        fixture.main { player.seekTo(SECONDS * 1_000L - 3_000) }
        val from = SystemClock.elapsedRealtime()
        fixture.await("plays from the target", player) { fixture.main { player.isPlaying && player.currentPosition >= SECONDS * 1_000L - 2_500 } }
        fixture.await("ends", player) { fixture.main { player.playbackState == Player.STATE_ENDED } }
        assertTrue(SystemClock.elapsedRealtime() - from < 6_000)
    }

    @Test fun aSingleRepeatedSongThatBreaksStopsInsteadOfLooping() = serving({ request ->
        if (request == 1) converted().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else MockResponse().setResponseCode(404)
    }) { player, url, _ ->
        fixture.main { player.repeatMode = Player.REPEAT_MODE_ALL }
        play(player, item("broken", url, SECONDS))
        var last = 0L
        val until = SystemClock.elapsedRealtime() + 40_000
        while (SystemClock.elapsedRealtime() < until && fixture.main { player.playerError == null || player.playbackState != Player.STATE_IDLE }) {
            last = neverBack(player, last)
            SystemClock.sleep(40)
        }
        assertTrue("half of it played", last > 3_000)
        // stays there, where it used to start over every few seconds
        repeat(20) { fixture.main { assertNotNull(player.playerError); assertFalse(player.isPlaying) }; SystemClock.sleep(100) }
    }

    @Test fun aStreamThatDriesUpShowsAsBufferingAndComesBack() = serving({
        // four seconds of audio, then nothing for a while, though not long enough to count as a lost connection
        converted().throttleBody(64_000, 7, java.util.concurrent.TimeUnit.SECONDS)
    }) { player, url, _ ->
        play(player, item("dry", url, SECONDS))
        fixture.await("buffers", player) { fixture.main { player.playbackState == Player.STATE_BUFFERING && !player.isPlaying } }
        val dry = fixture.main { player.currentPosition }
        assertTrue("stopped at $dry", dry in 2_500..5_500)
        fixture.await("plays on", player) { fixture.main { player.isPlaying && player.currentPosition > dry + 500 } }
        assertTrue("from where it stopped", fixture.main { player.currentPosition } < dry + 2_500)
    }

    @Test fun aSongTheServerRefusesIsSkipped() = serving({ MockResponse().setResponseCode(404) }) { player, url, _ ->
        val next = fixture.tone(44_100, 6)
        fixture.main {
            player.setMediaItems(listOf(item("gone", url, SECONDS), MediaItem.Builder().setMediaId("next").setUri(next.toURI().toString()).build()))
            player.prepare()
            player.play()
        }
        val until = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < until && !fixture.main { player.isPlaying && player.currentMediaItem?.mediaId == "next" }) SystemClock.sleep(50)
        fixture.main { assertEquals("next", player.currentMediaItem?.mediaId); assertTrue(player.isPlaying) }
    }

    // it ends the same way every time, so waiting for the connection would keep the music from going on
    @Test fun aSongCutShortOnTheServerIsSkipped() {
        val cut = playableFromTheStart("gapless/part1.m4a").let { it.copyOf(it.size * 2 / 3) }
        serving({ MockResponse().setHeader("Content-Type", "audio/mp4").setBody(Buffer().write(cut)) }) { player, url, _ ->
            val same = url.replace("/song", "/next")
            fixture.main {
                player.setMediaItems(listOf(item("cut", url, 1), item("next", same, 1), MediaItem.Builder().setMediaId("last")
                    .setUri(fixture.tone(44_100, 6).toURI().toString()).build()))
                player.prepare()
                player.play()
            }
            val until = SystemClock.elapsedRealtime() + 30_000
            while (SystemClock.elapsedRealtime() < until && !fixture.main { player.isPlaying && player.currentMediaItem?.mediaId == "last" }) SystemClock.sleep(50)
            fixture.main { assertEquals("last", player.currentMediaItem?.mediaId); assertTrue(player.isPlaying) }
        }
    }

    // each file moved on to used to be saved as the place in the book
    @Test fun aBookWhoseFilesAreRefusedStaysWhereItWasLeft() = serving({ MockResponse().setResponseCode(404) }) { player, url, requests ->
        val points = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication).container.resumePoints
        val id = "book-${System.nanoTime()}"
        val parts = List(4) { SpokenPart(id, it * 60_000L, 60_000, totalDurationMs = 240_000) }
        points.recordSpoken(parts[1], 34_000)
        fixture.main {
            player.setMediaItems(parts.mapIndexed { i, part ->
                MediaItem.Builder().setMediaId("$id-$i").setUri(url)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("File $i").setExtras(Bundle().apply { putSpokenPart(part) }).build()).build()
            }, 1, 34_000)
            player.prepare()
            player.play()
        }
        val until = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < until && !fixture.main { player.playerError != null && player.playbackState == Player.STATE_IDLE }) SystemClock.sleep(50)
        SystemClock.sleep(1_000)
        assertTrue(requests.get() > 0)
        fixture.main { assertNotNull(player.playerError); assertEquals(1, player.currentMediaItemIndex) }
        assertEquals(94_000L, points.spokenPositionMs(parts[1]))
    }

    private fun play(player: MediaController, item: MediaItem) {
        fixture.main { player.setMediaItem(item); player.prepare(); player.play() }
        fixture.await("starts", player) { fixture.main { player.isPlaying && player.currentPosition > 200 } }
    }

    /** The connection drops about six seconds in. A controller guesses positions while the player waits, but never one near the start. */
    private fun neverBack(player: MediaController, last: Long): Long {
        val now = fixture.main { player.currentPosition }
        assertTrue("went back from $last to $now", now >= minOf(last, 5_000L) - 1_500)
        return maxOf(last, now)
    }

    private fun followUntil(player: MediaController, target: Long): Long {
        var last = 0L
        val until = SystemClock.elapsedRealtime() + target + 15_000
        while (last < target && SystemClock.elapsedRealtime() < until) {
            last = neverBack(player, last)
            SystemClock.sleep(40)
        }
        return last
    }

    private fun item(id: String, url: String, seconds: Int) = MediaItem.Builder().setMediaId("$id-${System.nanoTime()}").setUri(url)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(Bundle().apply { putInt("aurora.durationSec", seconds) }).build()).build()

    /** An mp4 file with its index in front of the audio, as servers keep them; the asset has it at the end. */
    private fun playableFromTheStart(asset: String): ByteArray {
        val file = InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { it.readBytes() }
        val data = ByteBuffer.wrap(file)
        val boxes = generateSequence(0) { at -> (at + data.getInt(at)).takeIf { it < file.size } }
            .associate { String(file, it + 4, 4, Charsets.US_ASCII) to file.copyOfRange(it, it + data.getInt(it)) }
        val index = boxes.getValue("moov")
        val header = boxes.getValue("ftyp")
        val moved = header.size + index.size - generateSequence(0) { it + data.getInt(it) }.first { String(file, it + 4, 4, Charsets.US_ASCII) == "mdat" }
        val offsets = String(index, Charsets.ISO_8859_1).indexOf("stco") + 8
        val entries = ByteBuffer.wrap(index)
        repeat(entries.getInt(offsets)) { val at = offsets + 4 + it * 4; entries.putInt(at, entries.getInt(at) + moved) }
        return header + index + boxes.getValue("mdat")
    }

    private fun converted() = MockResponse().setHeader("Content-Type", "audio/aac").setChunkedBody(Buffer().write(audio), 4_096)

    private fun serving(answer: (Int) -> MockResponse, check: (MediaController, String, AtomicInteger) -> Unit) {
        audio
        val requests = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(requests.incrementAndGet())
        }
        server.start()
        try {
            fixture.withProcessingFixture(crossfadeSeconds = 0, errorsExpected = true) { player, _ -> check(player, server.url("/song").toString(), requests) }
        } finally { runCatching { server.shutdown() } } // a slowed-down answer may still be on its way
    }

    /** A quiet tone as bare AAC frames, a format that carries no length at all. */
    private fun adts(seconds: Int): ByteArray {
        val rate = 44_100
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val out = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        val total = rate * seconds
        var frame = 0
        var ended = false
        try {
            while (true) {
                if (!ended) codec.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { index ->
                    val input: ByteBuffer = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
                    val count = minOf(input.remaining() / 4, total - frame)
                    repeat(count) { val s = (sin(2 * PI * 440 * (frame + it) / rate) * 900).toInt().toShort(); input.putShort(s); input.putShort(s) }
                    ended = frame + count >= total
                    codec.queueInputBuffer(index, 0, count * 4, frame * 1_000_000L / rate, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    frame += count
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val size = info.size + 7
                    // layer 0, no crc, LC, 44.1 kHz (index 4), two channels
                    out.write(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, (0x80 or (size shr 11)).toByte(), (size shr 3 and 0xFF).toByte(),
                        (size and 7 shl 5 or 0x1F).toByte(), 0xFC.toByte()))
                    out.write(ByteArray(info.size).also { codec.getOutputBuffer(index)!!.apply { position(info.offset) }.get(it) })
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally { codec.stop(); codec.release() }
        return out.toByteArray()
    }

    private companion object { const val SECONDS = 12 }
}
