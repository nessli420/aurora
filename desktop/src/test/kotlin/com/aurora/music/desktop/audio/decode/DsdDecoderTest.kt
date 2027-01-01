package com.aurora.music.desktop.audio.decode

import com.aurora.music.data.CueClip
import com.aurora.music.data.SacdLink
import com.aurora.music.playback.dsd.DstFrameDecoder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin

class DsdDecoderTest {
    @get:Rule val temp = TemporaryFolder()
    private val dsd64 = 2_822_400

    private fun file(name: String, bytes: ByteArray) = File(temp.root, name).apply { writeBytes(bytes) }
    private fun url(file: File) = file.toPath().toUri().toString()
    private fun samples(source: String) = openSong(source).use { decodeAll(it, 777) }
    private fun byFfmpeg(file: File): SongDecoder = FfmpegDecoder.open(file.path)
    private fun words(source: String) = openSong(source) { true }.use { decoder -> decodeAll(decoder, 333).map { it.toInt() } }
    private fun wordsOf(vararg channels: ByteArray) = List(channels[0].size / 2 * 2) { i ->
        val channel = channels[minOf(i % 2, channels.size - 1)]
        (channel[i / 2 * 2].toInt() and 255 shl 8) or (channel[i / 2 * 2 + 1].toInt() and 255)
    }

    // a sample worked out bit by bit, with the bits of silence around the song
    private fun filtered(bitRate: Int, channel: ByteArray, frame: Int): Double {
        val taps = 512 * (bitRate / dsd64)
        val filter = DoubleArray(taps) { i ->
            val x = i - (taps - 1) / 2.0
            sin(2 * PI * 48_000.0 / bitRate * x) / x * (.42 - .5 * cos(2 * PI * i / (taps - 1)) + .08 * cos(4 * PI * i / (taps - 1)))
        }
        val from = frame * (bitRate / 176_400) - taps / 2
        return (0 until taps).sumOf { tap ->
            val bit = from + tap
            val byte = if (bit < 0 || bit >= channel.size * 8) DSD_IDLE else channel[bit / 8].toInt()
            filter[tap] * if (byte shr (7 - bit.mod(8)) and 1 == 1) 1 else -1
        } / filter.sum()
    }

    @Test fun everyContainerGivesTheFilteredBits() {
        for (rate in listOf(dsd64, dsd64 * 2, dsd64 * 8)) {
            val left = randomDsd(12_003, 1)
            val right = randomDsd(12_003, 2)
            val files = listOf(file("lsb$rate.dsf", dsf(rate, left, right)) to 2, file("msb$rate.dsf", dsf(rate, left, right, lsbFirst = false)) to 2,
                file("$rate.dff", dff(rate, left, right)) to 2, file("mono$rate.dsf", dsf(rate, left)) to 1, file("mono$rate.dff", dff(rate, left)) to 1)
            for ((file, channels) in files) openSong(file.path).use { decoder ->
                assertEquals(file.name, 176_400, decoder.info.sampleRate)
                assertEquals(channels, decoder.info.channels)
                assertEquals(rate, decoder.info.dsdRate)
                assertTrue(decoder.info.dsd && !decoder.info.dop && !decoder.cutFromAlbum)
                assertEquals(12_003L * 8000 / rate, decoder.info.durationMs)
                val all = decodeAll(decoder, 500)
                val frames = (12_003 * 8 + rate / 176_400 - 1) / (rate / 176_400)
                assertEquals(file.name, frames, all.size / 2)
                for (frame in listOf(0, 1, 2, 15, 499, 500, 501, frames / 2, frames - 2, frames - 1)) {
                    assertEquals("${file.name} at $frame", filtered(rate, left, frame), all[frame * 2], 1e-12)
                    assertEquals("${file.name} at $frame", filtered(rate, if (channels == 1) left else right, frame), all[frame * 2 + 1], 1e-12)
                }
            }
        }
    }

    @Test fun aSeekLandsOnTheSameSamples() {
        val left = randomDsd(300_000, 3)
        val right = randomDsd(300_000, 4)
        val dst = DstEncoder(2)
        val sources = listOf(file("a.dsf", dsf(dsd64 * 2, left, right)).path, file("a.dff", dff(dsd64 * 2, left, right)).path,
            file("dst.dff", dstDff(2, discFrames(left.copyOf(4704 * 30), right.copyOf(4704 * 30)).map(dst::uncoded))).path)
        for (source in sources) {
            val whole = samples(source)
            openSong(source).use { decoder ->
                val block = DoubleArray(512)
                for (frame in listOf(40_000L, 0L, 1L, 3L, 39_999L, 17_123L, 17_100L, whole.size / 2 - 1L)) {
                    decoder.seekToFrame(frame)
                    assertEquals(frame, decoder.positionFrames)
                    val count = decoder.read(block)
                    assertTrue(count > 0)
                    for (i in 0 until count * 2) assertEquals("$source at $frame + $i", whole[frame.toInt() * 2 + i], block[i], 0.0)
                }
                decoder.seekToFrame(whole.size + 5_000L)
                assertEquals(-1, decoder.read(block))
            }
        }
    }

    @Test fun rawSongsKeepEveryBit() {
        val left = randomDsd(50_002, 5)
        val right = randomDsd(50_002, 6)
        for (file in listOf(file("a.dsf", dsf(dsd64 * 4, left, right)), file("b.dsf", dsf(dsd64 * 4, left, right, lsbFirst = false)), file("a.dff", dff(dsd64 * 4, left, right)))) {
            openSong(file.path) { rate -> assertEquals(dsd64 * 4, rate); true }.use { decoder ->
                assertEquals(705_600, decoder.info.sampleRate)
                assertTrue(decoder.info.dop)
                assertEquals("Raw DSD", decoder.decoderName)
                assertEquals(wordsOf(left, right), decodeAll(decoder).map { it.toInt() })
                decoder.seekToFrame(12_345)
                assertEquals(wordsOf(left, right).drop(24_690), decodeAll(decoder).map { it.toInt() })
            }
        }
        assertEquals(wordsOf(left, left), words(file("mono.dff", dff(dsd64, left)).path))
    }

    @Test fun partsOfAnAlbumFileJoinWithoutASeam() {
        val left = randomDsd(400_000, 7)
        val file = file("album.dsf", dsf(dsd64, left, randomDsd(400_000, 8)))
        val whole = samples(file.path)
        val parts = listOf(CueClip(url(file), 0, 333), CueClip(url(file), 333, 701), CueClip(url(file), 701, null))
        assertArrayEquals(whole, parts.map { samples(it.url) }.reduce { a, b -> a + b }, 0.0)
        assertEquals(words(file.path), parts.flatMap { words(it.url) })
        assertEquals(listOf(false, true, true), parts.map { part -> openSong(part.url).use { it.cutFromAlbum } })
    }

    // ffmpeg is the judge of the encoder, so that the decoder is not only right about a mistake that both share
    @Test fun packedFramesComeOutBitForBit() {
        val left = dsdTone(dsd64, 4704 * 4, 1_000)
        val right = dsdTone(dsd64, 4704 * 4, 3_100, .3)
        val encoders = listOf(DstEncoder(2), DstEncoder(2, ownTables = false, halfChance = false, order = 128, prediction = 2),
            DstEncoder(2, order = 9, prediction = 0), DstEncoder(2, order = 24, prediction = -1), DstEncoder(1, order = 64, prediction = 2), DstEncoder(1, halfChance = false))
        encoders.forEachIndexed { i, encoder ->
            val channels = if (i < 4) 2 else 1
            val frames = (if (channels == 2) interleaved(left, right) else left).toList().chunked(4704 * channels).map { it.toByteArray() }
            val packed = frames.map(encoder::encode)
            assertTrue("$i: ${packed.map { it.size }}", packed.all { it.size < 4704 * channels * 9 / 10 })
            val file = file("$i.dff", dstDff(channels, packed))
            val plain = file("plain$i.dff", if (channels == 2) dff(dsd64, left, right) else dff(dsd64, left))
            assertArrayEquals("$i by ffmpeg", byFfmpeg(plain).use { decodeAll(it) }, byFfmpeg(file).use { decodeAll(it) }, 0.0)
            val decoder = DstFrameDecoder(channels)
            val output = ByteArray(decoder.frameBytes)
            packed.forEachIndexed { n, frame ->
                decoder.decode(frame, output)
                assertArrayEquals("$i frame $n", frames[n], output)
            }
            decoder.decode(encoder.uncoded(frames[1]), output)
            assertArrayEquals(frames[1], output)
            assertArrayEquals(samples(plain.path), samples(file.path), 0.0)
            assertEquals(words(plain.path), words(file.path))
        }
    }

    @Test fun theLengthOfAFileIsNotThatOfItsBlocks() {
        val second = randomDsd(352_800, 35)
        assertEquals(1_000L, openSong(file("second.dsf", dsf(dsd64, second, second)).path).use { it.info.durationMs })
    }

    // a file that had silence there from the start is what it has to sound like
    private fun withSilence(frames: List<ByteArray>, vararg at: Int) = frames.mapIndexed { i, frame -> if (i in at) ByteArray(frame.size) { DSD_IDLE.toByte() } else frame }

    private fun plain(name: String, frames: List<ByteArray>): String {
        val all = frames.reduce { a, b -> a + b }
        return file("$name.dff", dff(dsd64, *Array(2) { side -> ByteArray(all.size / 2) { all[it * 2 + side] } })).path
    }

    @Test fun aDamagedFrameIsSilentAndTheSongGoesOn() {
        val frames = discFrames(dsdTone(dsd64, 4704 * 6), dsdTone(dsd64, 4704 * 6, 2_000))
        val packed = frames.map(DstEncoder(2)::encode)
        val expected = plain("expected", withSilence(frames, 0, 3))
        // cut off, of a kind that isn't read, and not even begun
        for ((i, damaged) in listOf(byteArrayOf(0, 1, 2), packed[3].copyOf(packed[3].size * 3 / 4), packed[3].copyOf().apply { this[0] = 0x80.toByte() }, ByteArray(3_000) { -1 }).withIndex()) {
            val all = packed.toMutableList().apply { this[0] = byteArrayOf(0, 1, 2); this[3] = damaged }
            val dff = file("$i.dff", dstDff(2, all)).path
            val disc = file("$i.iso", sacdImage(all, listOf(DiscTrack(0, 6, "All")), dst = true)).path
            for (source in listOf(dff, disc)) {
                assertArrayEquals(samples(expected), samples(source), 0.0)
                assertEquals(words(expected), words(source))
            }
        }
    }

    @Test fun aDamagedNeighbourLeavesATrackOfADiscWhole() {
        val frames = discFrames(randomDsd(4704 * 7, 36), randomDsd(4704 * 7, 37))
        val tracks = listOf(DiscTrack(0, 3, "One"), DiscTrack(3, 4, "Two"))
        val encoder = DstEncoder(2)
        for (at in listOf(2, 3)) for (damaged in listOf(byteArrayOf(0, 1, 2), ByteArray(3_000) { 0x80.toByte() })) {
            val image = file("disc.iso", sacdImage(frames.mapIndexed { i, frame -> if (i == at) damaged else encoder.uncoded(frame) }, tracks, dst = true))
            fun track(number: Int) = SacdLink(url(image), number).url
            val expected = plain("expected", withSilence(frames, at))
            assertEquals(words(expected), words(track(1)) + words(track(2)))
            assertArrayEquals(samples(expected), samples(track(1)) + samples(track(2)), 0.0)
        }
    }

    @Test fun aDamagedSectorCostsOnlyItsFrames() {
        val frames = discFrames(randomDsd(4704 * 6, 38), randomDsd(4704 * 6, 39))
        for (dst in listOf(false, true)) {
            val image = sacdImage(frames.map { if (dst) DstEncoder(2).uncoded(it) else it }, listOf(DiscTrack(0, 6, "All")), dst)
            // the third sector of the second frame, which holds nothing of its neighbours
            image.fill(0, (580 + 5 + 2) * 2048, (580 + 5 + 3) * 2048)
            assertEquals(words(plain("expected", withSilence(frames, 1))), words(file("scratch $dst.iso", image).path))
        }
    }

    @Test fun whatIsDamagedThroughoutFails() {
        val frames = discFrames(dsdTone(dsd64, 4704), dsdTone(dsd64, 4704, 2_000)).map(DstEncoder(2)::encode)
        val bad = byteArrayOf(0, 1, 2)
        val other = frames[0].copyOf().apply { this[0] = 0x80.toByte() }
        assertEquals(77 * 4704, words(file("second.dff", dstDff(2, frames + List(75) { bad } + frames)).path).size)
        assertThrows(DecoderException::class.java) { words(file("longer.dff", dstDff(2, frames + List(76) { bad } + frames)).path) }
        assertThrows(DecoderException::class.java) { words(file("other.dff", dstDff(2, List(4) { other } + frames)).path) }
    }

    @Test fun brokenPackedFramesAreNotTakenForSound() {
        val encoder = DstEncoder(2)
        val good = discFrames(dsdTone(dsd64, 4704), dsdTone(dsd64, 4704, 2_000)).map(encoder::encode).single()
        val output = ByteArray(9408)
        val other = good.copyOf().apply { this[0] = 0x80.toByte() }
        assertThrows(UnsupportedOperationException::class.java) { DstFrameDecoder(2).decode(other, output) }
        assertThrows(IllegalArgumentException::class.java) { DstFrameDecoder(2).decode(byteArrayOf(0, 1, 2), output) }
    }

    @Test fun tracksOfADiscPlayAndJoin() {
        val left = randomDsd(4704 * 9, 9)
        val right = randomDsd(4704 * 9, 10)
        val whole = samples(file("whole.dff", dff(dsd64, left, right)).path)
        val encoder = DstEncoder(2)
        // the last frame belongs to no track, and before the third there is a pause
        val tracks = listOf(DiscTrack(0, 3, "One"), DiscTrack(3, 2, "Two", "Guest"), DiscTrack(6, 2, "Three"))
        for (dst in listOf(false, true)) {
            val frames = discFrames(left, right).map { if (dst) encoder.uncoded(it) else it }
            val image = file("disc $dst.iso", sacdImage(frames, tracks, dst))
            fun track(number: Int) = SacdLink(url(image), number).url
            // 2352 frames of pcm to a frame of the disc
            assertArrayEquals(whole.copyOf(5 * 2352 * 2 - 100), (samples(track(1)) + samples(track(2))).copyOf(5 * 2352 * 2 - 100), 0.0)
            assertEquals(wordsOf(left, right).subList(0, 5 * 4704), words(track(1)) + words(track(2)))
            assertEquals(wordsOf(left, right).subList(6 * 4704, 8 * 4704), words(track(3)))
            openSong(track(2)).use { decoder ->
                assertEquals(26L, decoder.info.durationMs)
                assertEquals(176_400, decoder.info.sampleRate)
                assertEquals("sacd", decoder.info.container)
                assertEquals(if (dst) "dst" else "dsd_msbf", decoder.info.codec)
                assertEquals(listOf("Two", "Guest", "Test album", "Test artist", 2), decoder.tags.run { listOf(title, artist, album, albumArtist, track) })
                assertTrue(decoder.info.dsd && decoder.cutFromAlbum)
                val all = decodeAll(decoder)
                decoder.seekToFrame(3_000)
                assertArrayEquals(all.copyOfRange(6_000, all.size), decodeAll(decoder), 0.0)
            }
            assertFalse(openSong(track(1)).use { it.cutFromAlbum } || openSong(track(3)).use { it.cutFromAlbum })
            val disc = words(image.path)
            assertEquals(8 * 4704, disc.size)
            assertEquals(wordsOf(left, right).subList(0, 5 * 4704) + List(4704) { 0x6969 } + words(track(3)), disc)
            assertThrows(DecoderException::class.java) { samples(track(4)) }
        }
        assertThrows(DecoderException::class.java) { samples(file("other.iso", ByteArray(2048 * 600)).path) }
        assertThrows(DecoderException::class.java) { samples(File(temp.root, "missing.iso").path) }
    }

    @Test fun theLevelIsThatOfFfmpeg() {
        val tone = dsdTone(dsd64, 352_800 / 5, 1_000)
        val file = file("tone.dsf", dsf(dsd64, tone, tone))
        fun level(samples: DoubleArray, rate: Int): Double {
            val from = rate / 50
            var re = 0.0; var im = 0.0
            for (i in 0 until rate / 10) {
                re += samples[(from + i) * 2] * cos(2 * PI * 1000 * i / rate); im += samples[(from + i) * 2] * sin(2 * PI * 1000 * i / rate)
            }
            return 2 * hypot(re, im) / (rate / 10)
        }
        val ours = level(samples(file.path), 176_400)
        val theirs = byFfmpeg(file).use { level(decodeAll(it), it.info.sampleRate) }
        assertEquals(.5, ours, 1e-4)
        assertTrue("$ours $theirs", abs(20 * log10(ours / theirs)) < .02)
    }

    @Test fun theHighestRateIsLeftToFfmpeg() {
        val fastest = file("dsd1024.dsf", dsf(45_158_400, randomDsd(8_192, 31), randomDsd(8_192, 32)))
        val fast = file("dsd512.dsf", dsf(22_579_200, randomDsd(8_192, 33), randomDsd(8_192, 34)))
        assertTrue(openSong(fastest.path).use { it is FfmpegDecoder && it.info.sampleRate == 352_800 })
        assertTrue(openSong(fast.path).use { it is DsdDecoder && it.info.sampleRate == 176_400 })
    }

    @Test fun seekingOverHttpAsksForTheRightPlace() {
        val left = randomDsd(1_000_000, 11)
        val body = dsf(dsd64, left, left)
        val asked = java.util.concurrent.CopyOnWriteArrayList<Long>()
        RawServer { request, output ->
            Regex("(?im)^range: bytes=(\\d+)-").find(request)?.let { asked += it.groupValues[1].toLong() }
            output.sendFile(request, body)
        }.use { server ->
            openSong("${server.base}/a.dsf") { true }.use { decoder ->
                assertTrue(decoder.info.seekable && decoder.overHttp)
                decoder.seekToFrame(480_000)
                val block = DoubleArray(2_000)
                val count = decoder.read(block)
                assertEquals(wordsOf(left, left).subList(960_000, 960_000 + count * 2), block.take(count * 2).map { it.toInt() })
                // the block that holds byte 960000 of each channel
                assertTrue("$asked", asked.last() in 92L + 960_000 / 4096 * 8192 - 65_536..92L + 960_000 / 4096 * 8192)
            }
        }
    }
}
