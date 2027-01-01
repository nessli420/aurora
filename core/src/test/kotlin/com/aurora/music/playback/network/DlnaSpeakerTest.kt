package com.aurora.music.playback.network

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.playback.network.audio.NetworkOutputPlan
import com.aurora.music.playback.network.audio.NetworkPcmProcessor
import com.aurora.music.playback.network.audio.NetworkWaveWriter
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** a speaker of each kind on this machine, which fetches its songs from the server the app has for that. */
class DlnaSpeakerTest {
    private var now = 1_000_000L
    private val media = ScopedMediaServer().apply { start(InetAddress.getByName("127.0.0.1")) }
    private val files = mutableListOf<File>()
    private val renderers = mutableListOf<FakeRenderer>()

    @After fun close() { renderers.forEach { it.close() }; media.close(); files.forEach { it.delete() } }

    private fun renderer(personality: Personality) = FakeRenderer(personality) { now }.also { renderers += it }
    private fun speaker(renderer: FakeRenderer, memory: ReceiverMemory = ReceiverMemory()) =
        DlnaSpeaker(DlnaClient().describe(renderer.location), memory = memory) { now }
    private fun file(bytes: ByteArray = ByteArray(0)) = File.createTempFile("aurora-dlna-", ".audio").also { it.writeBytes(bytes); files += it }
    private fun share(file: File, title: String, mimeType: String, audio: SharedAudio, durationMs: Long): DlnaMedia {
        val grant = media.grant(file, mimeType, allowedClient = InetAddress.getByName("127.0.0.1"), audio = audio)
        return DlnaMedia(grant.url("127.0.0.1", media.port), title, mimeType, audio, durationMs, file.length())
    }

    /** a sine at half of full scale, made ready as the app does it: through a gain, then in the form the speaker is up to. */
    private fun processed(speaker: DlnaSpeaker, title: String, rate: Int, seconds: Double = 1.0, gainDb: Float = -6f): DlnaMedia {
        val rack = ProcessingRack(enabled = true, nodes = listOf(ProcessingRackNode("00000000-0000-0000-0000-000000000001", "Gain", RackNodeKind.GAIN, audio = AudioPrefs(dspPreampDb = gainDb))))
        val graph = ProductionSerialRack.compile(rack, rate, null)
        val frames = (rate * seconds).toInt()
        val form = speaker.formats().pcm(rate, NetworkOutputPlan.bits(24, processed = true), (seconds * 1_000).toLong())
        val policy = OutputRatePolicy()
        val plan = NetworkOutputPlan(rate, 24, 2, processed = true, form, policy)
        val file = file()
        NetworkWaveWriter(file, form.sampleRate, dither = plan.dither, encoding = form.encoding, raw = form.raw).use { writer ->
            val processor = NetworkPcmProcessor(graph, writer, resampling = policy.resampler)
            val block = AudioBlock(graph.format, 256)
            var done = 0
            while (done < frames) {
                block.begin(minOf(256, frames - done))
                for (i in 0 until block.frameCount) for (channel in 0..1) block.samples[i * 2 + channel] = tone(done + i, rate)
                processor.append(block)
                done += block.frameCount
            }
            processor.finish()
            return share(file, title, form.mimeType, form.audio, writer.framesWritten * 1_000 / form.sampleRate)
        }
    }
    private fun tone(frame: Int, rate: Int) = 0.5 * sin(2 * PI * 997 * frame / rate)
    private fun silence(title: String, seconds: Int, bits: Int = 16): DlnaMedia =
        share(file(NetworkWaveWriter.header(seconds * 8_000L * bits / 4, 8_000, bits) + ByteArray(seconds * 8_000 * bits / 4)), title, "audio/wav",
            SharedAudio("audio/wav", 8_000, bits, 2), seconds * 1_000L)

    /** the samples as java's own reader of wav files sees them, left channel, full scale is 1. */
    private fun decoded(song: Fetched): Pair<AudioFormat, DoubleArray> = AudioSystem.getAudioInputStream(ByteArrayInputStream(song.bytes)).use { stream ->
        val bytes = stream.readAllBytes()
        assertEquals(stream.frameLength, bytes.size.toLong() / stream.format.frameSize)
        stream.format to samples(bytes, stream.format.sampleSizeInBits / 8, bigEndian = false)
    }
    private fun samples(bytes: ByteArray, width: Int, bigEndian: Boolean) = DoubleArray(bytes.size / (width * 2)) { frame ->
        val value = (0 until width).fold(0) { sum, i -> sum or ((bytes[frame * width * 2 + if (bigEndian) i else width - 1 - i].toInt() and 255) shl (24 - 8 * i)) }
        value / 2147483648.0
    }
    private fun error(samples: DoubleArray, rate: Int, gainDb: Double) = (rate / 10 until samples.size - rate / 10)
        .maxOf { abs(samples[it] - tone(it, rate) * 10.0.pow(gainDb / 20)) }

    @Test fun aCompleteSpeakerGetsTheSongsOwnRateIn24Bits() {
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer)
        speaker.load(processed(speaker, "Song", 96_000), 0)
        speaker.playing(true)
        val song = renderer.playing!!
        assertEquals("audio/x-wav", song.contentType)
        val (format, samples) = decoded(song)
        assertEquals(96_000f, format.sampleRate)
        assertEquals(24, format.sampleSizeInBits)
        assertEquals(2, format.channels)
        assertEquals(96_000, samples.size)
        assertTrue("a step of 24 bits at most", error(samples, 96_000, -6.0) < 1.01 / 8_388_608)
        // the header asks for more than 16 bits in the long form, with the id of pcm at its end
        assertEquals("feff", song.bytes.copyOfRange(20, 22).joinToString("") { "%02x".format(it) })
        assertEquals("0100000000001000800000aa00389b71", song.bytes.copyOfRange(44, 60).joinToString("") { "%02x".format(it) })
        assertEquals(song.bytes.size - 8L, java.nio.ByteBuffer.wrap(song.bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4).toLong())
    }

    @Test fun theDescriptionSaysTheSameAsTheFileAndTheHttpAnswer() {
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer)
        speaker.load(processed(speaker, "A & B", 44_100, seconds = 2.5), 0)
        speaker.playing(true)
        val song = renderer.playing!!
        assertEquals("A & B", song.title)
        assertEquals("44100", song.res("sampleFrequency"))
        assertEquals("24", song.res("bitsPerSample"))
        assertEquals("2", song.res("nrAudioChannels"))
        assertEquals((44_100 * 2.5).toInt() * 6 + 68, song.res("size").toInt())
        assertEquals(song.bytes.size.toString(), song.res("size"))
        assertEquals(song.headers["content-length"], song.res("size"))
        assertEquals("00:00:02.500", song.res("duration"))
        assertEquals("bytes", song.headers["accept-ranges"])
        assertEquals("Streaming", song.headers["transfermode.dlna.org"])
        assertEquals("http-get:*:${song.contentType}:${song.headers["contentfeatures.dlna.org"]}", song.res("protocolInfo"))
        assertTrue(song.res("protocolInfo"), "DLNA.ORG_OP=01;DLNA.ORG_CI=1;" in song.res("protocolInfo"))
    }

    @Test fun anUntouchedFileArrivesByteForByte() {
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer)
        val bytes = ByteArray(70_001) { (it * 31 + it / 251).toByte() }
        val audio = SharedAudio("audio/flac", 96_000, 24, 2, original = true)
        val name = speaker.formats().original(audio)!!
        speaker.load(share(file(bytes), "Song", name, audio, 200_000), 0)
        speaker.playing(true)
        val song = renderer.playing!!
        assertArrayEquals(bytes, song.bytes)
        assertEquals("audio/x-flac", song.contentType)
        assertTrue("nothing was converted", "DLNA.ORG_CI=0" in song.res("protocolInfo"))
        assertEquals("00:03:20.000", song.res("duration"))
    }

    @Test fun aSpeakerThatSaysNothingGets48And16WithDither() {
        for (personality in listOf(Personality.silent(), Personality(sink = null))) {
            val renderer = renderer(personality)
            val speaker = speaker(renderer)
            speaker.load(processed(speaker, "Song", 96_000), 0)
            speaker.playing(true)
            val (format, samples) = decoded(renderer.playing!!)
            assertEquals(48_000f, format.sampleRate)
            assertEquals(16, format.sampleSizeInBits)
            assertEquals("audio/wav", renderer.playing!!.contentType)
            assertEquals(44, renderer.playing!!.bytes.size - samples.size * 4)
            val worst = error(samples, 48_000, -6.0) * 32_768
            assertTrue("rounding alone stays under half a step, the noise goes up to one and a half: $worst", worst > .6 && worst < 1.6)
            assertNull(speaker.formats().original(SharedAudio("audio/flac", 44_100, 16, 2, original = true)))
        }
    }

    @Test fun aSpeakerWith16BitsNeverHasToRefuseAnything() {
        val renderer = renderer(Personality.plain())
        val speaker = speaker(renderer)
        speaker.load(processed(speaker, "Song", 88_200), 0)
        speaker.playing(true)
        val (format, samples) = decoded(renderer.playing!!)
        assertEquals("the plain half of 88.2", 44_100f, format.sampleRate)
        assertEquals(16, format.sampleSizeInBits)
        assertTrue(error(samples, 44_100, -6.0) * 32_768 < 1.6)
        assertEquals(1, renderer.count("SetAVTransportURI"))
    }

    @Test fun aSpeakerWithoutWavGetsItsSamplesHighByteFirst() {
        val renderer = renderer(Personality("http-get:*:audio/L16;rate=44100;channels=2:*,http-get:*:audio/L16;rate=48000;channels=2:*", plays = { !it.wave }))
        val speaker = speaker(renderer)
        speaker.load(processed(speaker, "Song", 44_100), 0)
        speaker.playing(true)
        val song = renderer.playing!!
        assertEquals("audio/L16;rate=44100;channels=2", song.contentType)
        assertEquals(44_100 * 4, song.bytes.size)
        assertTrue(error(samples(song.bytes, 2, bigEndian = true), 44_100, -6.0) * 32_768 < 1.6)
    }

    @Test fun aSpeakerThatPromisedTooMuchIsAskedOnlyOnce() {
        val memory = ReceiverMemory()
        val renderer = renderer(Personality(Personality.COMPLETE, plays = { it.bits <= 16 }))
        val speaker = speaker(renderer, memory)
        val deep = processed(speaker, "One", 44_100)
        assertEquals(24, deep.audio.bits)
        val fault = assertThrows(DlnaException::class.java) { speaker.load(deep, 0) }
        assertEquals(714, fault.code)
        assertTrue("there is a simpler form", speaker.refuse(deep.audio, fault))
        val again = processed(speaker, "One", 44_100)
        assertEquals(16, again.audio.bits)
        speaker.load(again, 0, again = true)
        speaker.playing(true)
        assertEquals("One", renderer.playing!!.title)
        assertEquals("the next song", 16, processed(speaker, "Two", 48_000).audio.bits)
        assertEquals("the next connection", 16, processed(speaker(renderer, memory), "Two", 48_000).audio.bits)
        assertFalse("a lost answer says nothing about the format", speaker.refuse(again.audio, DlnaException("Receiver did not respond.")))
    }

    @Test fun aSpeakerThatFailsInSilenceIsFoundOutToo() {
        val memory = ReceiverMemory()
        val renderer = renderer(Personality(Personality.COMPLETE, plays = { it.bits <= 16 }, names = false))
        val speaker = speaker(renderer, memory)
        val deep = processed(speaker, "One", 44_100, seconds = 30.0)
        speaker.load(deep, 0)
        speaker.playing(true)
        assertNull("it may still be getting going", speaker.status().end)
        now += 3_100
        assertEquals(SongEnd.FAILED, speaker.status().end)
        assertTrue(speaker.refuse(deep.audio))
        val again = processed(speaker, "One", 44_100, seconds = 30.0)
        assertEquals(16, again.audio.bits)
        speaker.load(again, 0, again = true)
        speaker.playing(true)
        now += 2_000
        assertTrue(speaker.status().playing)
        memory.forgive()
        assertTrue("remembered, since this one plays", deep.audio in memory)
    }

    @Test fun theNextSongFollowsWithoutAGap() {
        for (says in listOf(true, false)) {
            val renderer = renderer(Personality(Personality.COMPLETE, saysTrack = says))
            val speaker = speaker(renderer)
            val songs = listOf("One", "Two", "Three").map { silence(it, 20) }
            speaker.load(songs[0], 0)
            speaker.playing(true)
            for ((index, song) in songs.withIndex()) {
                songs.getOrNull(index + 1)?.let { assertTrue(speaker.follow(it)) }
                while (true) {
                    val state = speaker.status()
                    if (state.url != song.url || state.end != null) break
                    assertTrue(state.playing)
                    now += 750
                }
                val state = speaker.status()
                if (index == 2) assertEquals(SongEnd.FINISHED, state.end)
                else {
                    assertEquals(songs[index + 1].url, state.url)
                    assertNull(state.end)
                    assertTrue("${state.positionMs}", state.positionMs in 0..1_500)
                    assertEquals(20_000L, state.durationMs)
                }
            }
            assertEquals(listOf("One", "Two", "Three"), renderer.heard.map { it.title })
            assertEquals(listOf(0L, 0L), renderer.gaps.toList())
            assertEquals("sent only once by hand", 1, renderer.count("SetAVTransportURI"))
        }
    }

    @Test fun aNextSongThatWasTakenBackDoesNotPlay() {
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        assertTrue(speaker.follow(silence("Wrong", 20)))
        assertEquals("Wrong", renderer.lined!!.title)
        assertTrue(speaker.follow(null))
        assertNull(renderer.lined)
        assertTrue(speaker.follow(silence("Right", 20)))
        now += 20_500
        assertTrue(speaker.status().playing)
        assertEquals(listOf("One", "Right"), renderer.heard.map { it.title })
    }

    @Test fun aNextSongTakenBackTooLateIsNamed() {
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        val wrong = silence("Wrong", 20)
        speaker.follow(wrong)
        now += 19_500
        speaker.status()
        now += 700
        speaker.follow(null)
        assertEquals("whoever asked can tell that it is not the song it should be", wrong.url, speaker.status().url)
    }

    @Test fun anotherSongIsNeverFollowedByWhatWasLinedUpBefore() {
        val renderer = renderer(Personality(Personality.COMPLETE, clearsNext = false))
        val speaker = speaker(renderer)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        speaker.follow(silence("Two", 20))
        speaker.load(silence("Nine", 20), 0)
        assertNull(renderer.lined)
        speaker.playing(true)
        now += 21_000
        assertEquals(SongEnd.FINISHED, speaker.status().end)
        assertEquals(listOf("One", "Nine"), renderer.heard.map { it.title })
    }

    @Test fun aSpeakerWithoutANextSongIsNotAskedForIt() {
        val without = renderer(Personality.withoutNext())
        val speaker = speaker(without)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        assertFalse(speaker.follow(silence("Two", 20)))
        assertFalse(speaker.takesNext)
        assertEquals(0, without.count("SetNextAVTransportURI"))
        now += 21_000
        assertEquals(SongEnd.FINISHED, speaker.status().end)

        val refusing = renderer(Personality.refusingNext())
        val other = speaker(refusing)
        other.load(silence("One", 20), 0)
        other.playing(true)
        repeat(4) { assertFalse(other.follow(silence("Two", 20))) }
        assertEquals("two refusals are enough", 2, refusing.count("SetNextAVTransportURI"))
        now += 21_000
        assertEquals("the end of a song is still seen at once", SongEnd.FINISHED, other.status().end)
    }

    @Test fun aSpeakerThatForgetsItsNextSongIsNotLeftInSilence() {
        val memory = ReceiverMemory()
        val renderer = renderer(Personality(Personality.COMPLETE, usesNext = false))
        val speaker = speaker(renderer, memory)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        assertTrue(speaker.follow(silence("Two", 20)))
        speaker.status()
        now += 20_100
        val waiting = speaker.status()
        assertNull(waiting.end)
        assertTrue(waiting.buffering)
        now += 1_300
        assertEquals(SongEnd.FINISHED, speaker.status().end)
        assertEquals("once can be bad luck", true, memory.takesNext)
        speaker.load(silence("Two", 20), 0)
        speaker.playing(true)
        speaker.follow(silence("Three", 20))
        speaker.status()
        now += 20_100
        speaker.status()
        now += 1_300
        assertEquals(SongEnd.FINISHED, speaker.status().end)
        assertEquals("the next ones are sent the old way", false, memory.takesNext)
    }

    @Test fun aNextSongThatCameTooLateOrAStopNearTheEndIsNotTheSpeakersFault() {
        val memory = ReceiverMemory()
        val renderer = renderer(Personality.complete())
        val speaker = speaker(renderer, memory)
        repeat(3) { round ->
            speaker.load(silence("One", 20), 0)
            speaker.playing(true)
            now += 19_700
            speaker.status()
            now += 400
            assertTrue(speaker.follow(silence("Late $round", 20)))
            assertNull(speaker.status().end)
            now += 1_300
            assertEquals(SongEnd.FINISHED, speaker.status().end)
        }
        assertTrue(speaker.takesNext)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        speaker.follow(silence("Two", 20))
        now += 17_000
        speaker.status()
        renderer.pressStop()
        speaker.status()
        now += 1_300
        speaker.status()
        assertTrue(speaker.takesNext)
    }

    @Test fun aNextSongThatASpeakerWontForgetIsShownForWhatItIs() {
        val renderer = renderer(Personality(Personality.COMPLETE, refusesEmpty = true))
        val speaker = speaker(renderer)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        val kept = silence("Kept", 60)
        speaker.follow(kept)
        assertTrue(speaker.follow(null))
        now += 19_500
        speaker.status()
        now += 700
        speaker.status().let { assertEquals(kept.url, it.url); assertEquals(60_000L, it.durationMs); assertNull(it.end) }
        now += 30_000
        assertEquals(30_000L, speaker.status().positionMs)
        renderer.pressStop()
        speaker.status().let { assertEquals(SongEnd.TAKEN, it.end); assertEquals(kept.url, it.url) }
    }

    @Test fun aNextSongThatOutlivesAStopIsNoticedToo() {
        val renderer = renderer(Personality(Personality.COMPLETE, refusesEmpty = true, clearsNext = false))
        val speaker = speaker(renderer)
        speaker.load(silence("One", 20), 0)
        speaker.playing(true)
        val kept = silence("Kept", 60)
        speaker.follow(kept)
        speaker.stop()
        val other = silence("Other", 20)
        speaker.load(other, 0)
        speaker.playing(true)
        now += 19_500
        assertEquals(other.url, speaker.status().url)
        now += 700
        assertEquals("whoever asked can send the right one", kept.url, speaker.status().url)
    }

    @Test fun aSpeakerThatNamesTheFirstSongForEverIsStillFollowed() {
        val renderer = renderer(Personality(Personality.COMPLETE, stuck = true))
        val speaker = speaker(renderer)
        val songs = listOf("One", "Two", "Three").mapIndexed { index, title -> silence(title, 20 + 10 * index) }
        speaker.load(songs[0], 0)
        speaker.playing(true)
        for (index in 1..2) {
            speaker.follow(songs[index])
            // wound back over there, which is no new song
            now += 17_000 + 10_000L * (index - 1)
            speaker.status()
            renderer.seekThere(3_000)
            now += 700
            assertEquals(songs[index - 1].url, speaker.status().url)
            while (renderer.playing!!.title == songs[index - 1].title) { assertEquals(songs[index - 1].url, speaker.status().url); now += 750 }
            assertEquals(songs[index].url, speaker.status().url)
        }
        now += 41_000
        assertEquals(SongEnd.FINISHED, speaker.status().end)
        assertEquals(listOf("One", "Two", "Three"), renderer.heard.map { it.title })
    }

    @Test fun aFileThatHoldsLessThanItSaysStillEnds() {
        for (pressed in listOf(false, true)) {
            val renderer = renderer(Personality.withoutNext())
            val speaker = speaker(renderer)
            val cut = silence("Cut", 20).let { it.copy(durationMs = 35_000, audio = it.audio.copy(original = true)) }
            speaker.load(cut, 0)
            speaker.playing(true)
            now += 12_000
            speaker.status()
            if (pressed) renderer.pressStop() else { now += 7_500; speaker.status(); now += 750 }
            assertEquals(if (pressed) SongEnd.TAKEN else SongEnd.FINISHED, speaker.status().end)
        }
    }

    @Test fun aSongThatPlayedForAWhileDidNotFailForItsFormat() {
        val speaker = speaker(renderer(Personality.complete()))
        val song = processed(speaker, "One", 44_100, seconds = 30.0)
        speaker.load(song, 0)
        speaker.playing(true)
        now += 8_000
        speaker.status()
        assertFalse(speaker.refuse(song.audio))
        assertEquals(24, processed(speaker, "Two", 44_100).audio.bits)
    }

    @Test fun aSlowSpeakerGetsEverythingAllTheSame() {
        val renderer = renderer(Personality.slow(400))
        val speaker = speaker(renderer)
        speaker.load(processed(speaker, "One", 44_100, seconds = 20.0), 0)
        speaker.playing(true)
        assertEquals(24, renderer.playing!!.bits)
        assertTrue(speaker.follow(silence("Two", 20)))
        now += 20_500
        assertEquals("Two", renderer.playing!!.title)
        assertTrue(speaker.status().playing)
    }

    @Test fun aSeekAndAPauseKeepTheNextSongLinedUp() = listOf(true, false).forEach { says ->
        val renderer = renderer(Personality(Personality.COMPLETE, saysTrack = says))
        val speaker = speaker(renderer)
        speaker.load(silence("One", 60), 5_000)
        speaker.playing(true)
        assertEquals(5_000L, renderer.positionMs)
        speaker.follow(silence("Two", 20))
        now += 10_000
        speaker.playing(false)
        now += 100_000
        assertEquals(15_000L, speaker.status().positionMs)
        speaker.playing(true)
        speaker.seek(58_000)
        assertEquals(58_000L, speaker.status().positionMs)
        speaker.seek(1_000)
        assertEquals("One", renderer.playing!!.title)
        assertEquals("going back near the end is no new song", 1_000L, speaker.status().positionMs)
        repeat(75) { now += 750; assertEquals("nor is its end the second time", 60_000L, speaker.status().durationMs) }
        speaker.seek(59_000)
        speaker.status()
        now += 1_200
        assertEquals(20_000L, speaker.status().durationMs)
        assertEquals(listOf("One", "Two"), renderer.heard.map { it.title })
    }
}
