package com.aurora.music.desktop.audio.decode

import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.lossless.ChannelSource
import com.aurora.music.playback.lossless.LosslessReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.Pointer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The readers of core against ffmpeg and against the samples that went in. Samples are 32 bits here, with the empty bits below. */
class LosslessFormatsTest {
    @get:Rule val folder = TemporaryFolder()

    @Before fun ready() = FfmpegRuntime.init()

    private fun samples(frames: Int, channels: Int, bits: Int, seed: Int = 1): IntArray {
        val random = Random(seed)
        val top = (1L shl bits - 1) - 1
        return IntArray(frames * channels) {
            val t = it / channels
            val c = it % channels
            val value = when (t * 6 / frames) {
                0 -> 0.6 * sin(2 * PI * (440 + 110 * c) * t / 44_100) + random.nextDouble(-0.01, 0.01)
                1 -> 0.0
                2 -> random.nextDouble(-1.0, 1.0)
                3 -> if (t / 50 % 2 == 0) 1.0 else -1.0
                4 -> 0.3 * sin(2 * PI * 200 * t / 44_100)
                else -> random.nextInt(-2, 3).toDouble() / top
            }
            (value * top).toLong().coerceIn(-top - 1, top).toInt() shl 32 - bits
        }
    }

    private fun low(samples: IntArray, bits: Int) = IntArray(samples.size) { samples[it] shr 32 - bits }

    private fun floats(frames: Int, channels: Int): IntArray {
        val random = Random(5)
        return IntArray(frames * channels) {
            val t = it / channels
            when (t * 5 / frames) {
                0 -> (0.7 * sin(2 * PI * 300 * t / 44_100)).toFloat()
                1 -> if (t % 7 == 0) -0f else 0f
                2 -> random.nextFloat() * 1e-6f
                3 -> random.nextInt(-32768, 32768) / 32768f
                else -> (random.nextFloat() - 0.5f) * 3
            }.toRawBits()
        }
    }

    private fun encode(name: String, muxer: String, codecName: String, samples: IntArray, channels: Int, format: Int, rawBits: Int = 0, rate: Int = 44_100): File {
        val file = folder.newFile(name)
        val codec = avcodec_find_encoder_by_name(codecName) ?: error(codecName)
        val output = AVFormatContext(null as Pointer?)
        check(avformat_alloc_output_context2(output, null, muxer, file.absolutePath) >= 0)
        val context = avcodec_alloc_context3(codec)
        context.sample_rate(rate).sample_fmt(format).time_base(av_make_q(1, rate))
        if (rawBits > 0) context.bits_per_raw_sample(rawBits)
        av_channel_layout_default(context.ch_layout(), channels)
        check(avcodec_open2(context, codec, null as AVDictionary?) >= 0) { "could not open $codecName" }
        val stream = avformat_new_stream(output, null)
        avcodec_parameters_from_context(stream.codecpar(), context)
        stream.time_base(context.time_base())
        val io = AVIOContext(null as Pointer?)
        check(avio_open(io, file.absolutePath, AVIO_FLAG_WRITE) >= 0)
        output.pb(io)
        check(avformat_write_header(output, null as AVDictionary?) >= 0)
        val packet = av_packet_alloc()
        fun drain() {
            while (avcodec_receive_packet(context, packet) == 0) {
                av_packet_rescale_ts(packet, context.time_base(), stream.time_base())
                packet.stream_index(0)
                check(av_interleaved_write_frame(output, packet) >= 0)
            }
        }
        val step = context.frame_size().takeIf { it > 0 } ?: 1000
        val total = samples.size / channels
        val width = av_get_bytes_per_sample(format)
        for (from in 0 until total step step) {
            val frame = av_frame_alloc()
            frame.nb_samples(minOf(step, total - from)); frame.format(format); frame.sample_rate(rate); frame.pts(from.toLong())
            av_channel_layout_copy(frame.ch_layout(), context.ch_layout())
            check(av_frame_get_buffer(frame, 0) >= 0)
            val planar = av_sample_fmt_is_planar(format) != 0
            for (plane in 0 until if (planar) channels else 1) {
                val values = IntArray(frame.nb_samples() * if (planar) 1 else channels) { samples[from * channels + if (planar) it * channels + plane else it] }
                val bytes = ByteBuffer.allocate(values.size * width).order(ByteOrder.LITTLE_ENDIAN)
                for (value in values) when (av_get_packed_sample_fmt(format)) {
                    AV_SAMPLE_FMT_U8 -> bytes.put(((value shr 24) + 128).toByte())
                    AV_SAMPLE_FMT_S16 -> bytes.putShort((value shr 16).toShort())
                    AV_SAMPLE_FMT_DBL -> bytes.putDouble(Float.fromBits(value).toDouble())
                    else -> bytes.putInt(value)
                }
                BytePointer(frame.extended_data().get(BytePointer::class.java, plane.toLong())).put(bytes.array(), 0, bytes.capacity())
            }
            check(avcodec_send_frame(context, frame) >= 0)
            av_frame_free(frame)
            drain()
        }
        avcodec_send_frame(context, null)
        drain()
        av_write_trailer(output)
        av_packet_free(packet)
        avcodec_free_context(context)
        avio_closep(output.pb())
        avformat_free_context(output)
        return file
    }

    private fun ffmpeg(file: File, strict: Boolean = true): IntArray {
        val input = AVFormatContext(null as Pointer?)
        check(avformat_open_input(input, file.absolutePath, null, null as AVDictionary?) >= 0) { "ffmpeg can not open ${file.name}" }
        check(avformat_find_stream_info(input, null as AVDictionary?) >= 0)
        val parameters = input.streams(0).codecpar()
        val codec = avcodec_find_decoder(parameters.codec_id())
        val context = avcodec_alloc_context3(codec)
        avcodec_parameters_to_context(context, parameters)
        // checksums count, and a wrong one is an error
        if (strict) context.err_recognition(1 or 8)
        check(avcodec_open2(context, codec, null as AVDictionary?) >= 0)
        val channels = parameters.ch_layout().nb_channels()
        val packet = av_packet_alloc()
        val frame = av_frame_alloc()
        val out = ByteArrayOutputStream()
        fun drain() {
            while (true) {
                val result = avcodec_receive_frame(context, frame)
                if (result < 0) { check(result == AVERROR_EOF() || result == AVERROR_EAGAIN() || !strict) { "ffmpeg can not decode ${file.name}: $result" }; return }
                val format = frame.format()
                val width = av_get_bytes_per_sample(format)
                val planar = av_sample_fmt_is_planar(format) != 0
                val planes = Array(if (planar) channels else 1) { plane ->
                    val bytes = ByteArray(frame.nb_samples() * width * if (planar) 1 else channels)
                    BytePointer(frame.extended_data().get(BytePointer::class.java, plane.toLong())).get(bytes)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                }
                val ints = ByteBuffer.allocate(frame.nb_samples() * channels * 4)
                for (i in 0 until frame.nb_samples() * channels) {
                    val bytes = planes[if (planar) i % channels else 0]
                    val at = (if (planar) i / channels else i) * width
                    ints.putInt(when (av_get_packed_sample_fmt(format)) {
                        AV_SAMPLE_FMT_U8 -> (bytes.get(at).toInt() and 255) - 128 shl 24
                        AV_SAMPLE_FMT_S16 -> bytes.getShort(at).toInt() shl 16
                        AV_SAMPLE_FMT_DBL -> bytes.getDouble(at).toFloat().toRawBits()
                        else -> bytes.getInt(at)
                    })
                }
                out.write(ints.array())
            }
        }
        while (av_read_frame(input, packet) >= 0) {
            if (packet.stream_index() == 0) { check(avcodec_send_packet(context, packet) >= 0 || !strict) { "ffmpeg refuses a packet of ${file.name}" }; drain() }
            av_packet_unref(packet)
        }
        avcodec_send_packet(context, null)
        drain()
        av_packet_free(packet); av_frame_free(frame); avcodec_free_context(context); avformat_close_input(input)
        val bytes = ByteBuffer.wrap(out.toByteArray())
        return IntArray(bytes.capacity() / 4) { bytes.getInt() }
    }

    private fun <T> open(file: File, use: (LosslessReader) -> T): T = FileChannel.open(file.toPath()).use { use(LosslessReader.open(ChannelSource(it)) ?: error("not known: ${file.name}")) }

    private fun LosslessReader.rest(most: Int = Int.MAX_VALUE): IntArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(info.frameBytes * 777)
        while (out.size() / info.frameBytes < most) { val count = read(buffer); if (count == 0) break; out.write(buffer, 0, count * info.frameBytes) }
        val bytes = out.toByteArray()
        val width = info.encoding.bytesPerSample
        return IntArray(minOf(bytes.size.toLong() / width, most.toLong() * info.channels).toInt()) { i ->
            var value = 0
            for (k in 0 until width) value = value or ((bytes[i * width + k].toInt() and 255) shl 8 * (4 - width + k))
            value
        }
    }

    /** All of it, then parts from places all over the file. */
    private fun check(file: File, codec: String, bits: Int, encoding: PcmEncoding, expected: IntArray, channels: Int, rate: Int = 44_100, byFfmpeg: Boolean = true) {
        if (byFfmpeg) assertArrayEquals("ffmpeg, ${file.name}", expected, ffmpeg(file))
        open(file) { reader ->
            assertEquals(codec, reader.info.codec)
            assertEquals(bits, reader.info.bits)
            assertEquals(encoding, reader.info.encoding)
            assertEquals(channels, reader.info.channels)
            assertEquals(rate, reader.info.sampleRate)
            val frames = expected.size / channels
            assertEquals(frames.toLong(), reader.info.frames)
            assertArrayEquals(file.name, expected, reader.rest())
            val random = Random(3)
            for (to in listOf(0, frames - 1, 1, frames / 2) + List(12) { random.nextInt(frames) }) {
                reader.seek(to.toLong())
                val length = minOf(1500, frames - to)
                assertArrayEquals("${file.name} from $to", expected.copyOfRange(to * channels, (to + length) * channels), reader.rest(length))
                assertEquals(to.toLong() + length, reader.frame.coerceAtMost(to.toLong() + length))
            }
            reader.seek(frames.toLong())
            assertEquals(0, reader.rest().size)
        }
    }

    @Test fun aiff() {
        val s16 = PcmEncoding.SIGNED_16_LE
        for (channels in listOf(1, 2, 6)) {
            check(encode("s8-$channels.aiff", "aiff", "pcm_s8", samples(9000, channels, 8), channels, AV_SAMPLE_FMT_U8), "AIFF", 8, s16, samples(9000, channels, 8), channels)
            check(encode("s16-$channels.aiff", "aiff", "pcm_s16be", samples(9000, channels, 16), channels, AV_SAMPLE_FMT_S16), "AIFF", 16, s16, samples(9000, channels, 16), channels)
        }
        check(encode("s24.aiff", "aiff", "pcm_s24be", samples(9001, 2, 24), 2, AV_SAMPLE_FMT_S32, rate = 192_000), "AIFF", 24, PcmEncoding.SIGNED_24_LE, samples(9001, 2, 24), 2, 192_000)
        check(encode("s32.aiff", "aiff", "pcm_s32be", samples(9001, 2, 32), 2, AV_SAMPLE_FMT_S32, rate = 11_025), "AIFF", 32, PcmEncoding.SIGNED_32_LE, samples(9001, 2, 32), 2, 11_025)
        check(encode("sowt.aifc", "aiff", "pcm_s16le", samples(9001, 2, 16), 2, AV_SAMPLE_FMT_S16), "AIFF", 16, s16, samples(9001, 2, 16), 2)
        check(encode("fl32.aifc", "aiff", "pcm_f32be", floats(9001, 2), 2, AV_SAMPLE_FMT_FLT), "AIFF", 32, PcmEncoding.FLOAT_32_LE, floats(9001, 2), 2)
        check(encode("fl64.aifc", "aiff", "pcm_f64be", floats(9001, 2), 2, AV_SAMPLE_FMT_DBL), "AIFF", 64, PcmEncoding.FLOAT_32_LE, floats(9001, 2), 2)
    }

    @Test fun tta() {
        for (channels in listOf(1, 2, 6)) {
            check(encode("u8-$channels.tta", "tta", "tta", samples(120_000, channels, 8), channels, AV_SAMPLE_FMT_U8), "TTA", 8, PcmEncoding.SIGNED_16_LE, samples(120_000, channels, 8), channels)
            check(encode("s16-$channels.tta", "tta", "tta", samples(120_000, channels, 16), channels, AV_SAMPLE_FMT_S16), "TTA", 16, PcmEncoding.SIGNED_16_LE, samples(120_000, channels, 16), channels)
            check(encode("s24-$channels.tta", "tta", "tta", samples(120_000, channels, 24), channels, AV_SAMPLE_FMT_S32, 24, 96_000), "TTA", 24, PcmEncoding.SIGNED_24_LE,
                samples(120_000, channels, 24), channels, 96_000)
        }
    }

    @Test fun wavpack() {
        for (channels in listOf(1, 2, 5, 6)) {
            check(encode("s16-$channels.wv", "wv", "wavpack", samples(200_000, channels, 16), channels, AV_SAMPLE_FMT_S16P), "WAVPACK", 16, PcmEncoding.SIGNED_16_LE,
                samples(200_000, channels, 16), channels)
        }
        check(encode("u8.wv", "wv", "wavpack", samples(100_000, 2, 8), 2, AV_SAMPLE_FMT_U8P), "WAVPACK", 8, PcmEncoding.SIGNED_16_LE, samples(100_000, 2, 8), 2)
        check(encode("s24.wv", "wv", "wavpack", samples(100_000, 2, 24), 2, AV_SAMPLE_FMT_S32P, 24, 96_000), "WAVPACK", 24, PcmEncoding.SIGNED_24_LE, samples(100_000, 2, 24), 2, 96_000)
        check(encode("s32.wv", "wv", "wavpack", samples(100_000, 2, 32), 2, AV_SAMPLE_FMT_S32P), "WAVPACK", 32, PcmEncoding.SIGNED_32_LE, samples(100_000, 2, 32), 2)
        check(encode("float.wv", "wv", "wavpack", floats(100_000, 2), 2, AV_SAMPLE_FMT_FLTP), "WAVPACK", 32, PcmEncoding.FLOAT_32_LE, floats(100_000, 2), 2)
        check(encode("odd rate.wv", "wv", "wavpack", samples(100_000, 2, 16), 2, AV_SAMPLE_FMT_S16P, rate = 37_800), "WAVPACK", 16, PcmEncoding.SIGNED_16_LE, samples(100_000, 2, 16), 2, 37_800)
    }

    @Test fun monkeysAudio() {
        for (version in listOf(3990, 3980)) for (level in 1000..5000 step 1000) for (channels in 1..2) {
            val frames = if (level == 5000) 26_000 else 60_000
            val bits = if (channels == 1) 24 else 16
            val file = folder.newFile("$version-$level-$channels.ape")
            file.writeBytes(ApeEncoder(version, level, bits, channels, frameLength = 11_003).encode(low(samples(frames, channels, bits), bits)))
            check(file, "APE", bits, if (bits == 24) PcmEncoding.SIGNED_24_LE else PcmEncoding.SIGNED_16_LE, samples(frames, channels, bits), channels)
        }
        for ((bits, channels) in listOf(8 to 1, 8 to 2, 24 to 2)) {
            val file = folder.newFile("$bits-$channels.ape")
            file.writeBytes(ApeEncoder(3990, 3000, bits, channels, 96_000, 11_003).encode(low(samples(60_000, channels, bits), bits)))
            check(file, "APE", bits, if (bits == 24) PcmEncoding.SIGNED_24_LE else PcmEncoding.SIGNED_16_LE, samples(60_000, channels, bits), channels, 96_000)
        }
    }

    @Test fun olderMonkeysAudio() {
        for ((level, channels) in listOf(2000 to 2, 4000 to 1)) {
            val file = folder.newFile("3970-$level.ape")
            file.writeBytes(ApeEncoder(3970, level, 16, channels).encode(low(samples(310_000, channels, 16), 16)))
            check(file, "APE", 16, PcmEncoding.SIGNED_16_LE, samples(310_000, channels, 16), channels)
        }
    }

    // both channels the same, and nothing at all, have their own short forms
    @Test fun monkeysAudioShortForms() {
        val source = samples(40_000, 1, 16).let { mono -> IntArray(80_000) { if (it < 44_012) 0 else mono[it / 2] } }
        val file = folder.newFile("same.ape")
        file.writeBytes(ApeEncoder(3990, 2000, 16, 2, frameLength = 11_003).encode(low(source, 16)))
        check(file, "APE", 16, PcmEncoding.SIGNED_16_LE, source, 2)
    }

    /**
     * Nothing here writes hybrid files, so this makes up blocks from noise. They are no music and their checksums are wrong,
     * but every decoder has to make the same samples of the same bits.
     */
    @Test fun hybridWavpackAsFfmpegReadsIt() {
        val random = Random(11)
        var compared = 0
        for (round in 0 until 160) {
            val mono = round % 4 == 0
            val bytes = 2 + round / 4 % 2
            var flags = (bytes - 1) or 8 or 0x800 or 0x1000 or (9 shl 23)
            if (mono) flags = flags or 4 else if (random.nextBoolean()) flags = flags or 0x10
            // ffmpeg balances two channels with or without the second flag, encoders always set both
            if (random.nextInt(3) > 0) flags = flags or 0x200 or if (mono) 0 else 0x400
            val body = ByteArrayOutputStream()
            fun part(id: Int, data: ByteArray) {
                val words = (data.size + 1) / 2
                body.write(id or (if (data.size % 2 != 0) 0x40 else 0) or 0x80)
                body.write(words); body.write(words shr 8); body.write(words shr 16)
                body.write(data); if (data.size % 2 != 0) body.write(0)
            }
            fun shorts(count: Int, most: Int) = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(count) { putShort(random.nextInt(0, most).toShort()) } }.array()
            val sides = if (mono) 1 else 2
            val terms = List(random.nextInt(1, 6)) { (listOf(1, 2, 3, 4, 5, 6, 7, 8, 17, 18) + if (mono) emptyList() else listOf(-1, -2, -3)).random(random) }
            part(2, ByteArray(terms.size) { (terms[it] + 5 or (random.nextInt(8) shl 5)).toByte() })
            part(3, ByteArray(terms.size * sides) { random.nextInt(-100, 100).toByte() })
            part(4, shorts(terms.sumOf { if (it > 8) 2 else if (it < 0) 1 else it } * sides, 2500))
            part(5, shorts(3 * sides, 2800))
            part(6, shorts(sides * (if (flags and 0x200 != 0) 2 else 1), if (flags and 0x200 != 0) 1500 else 2300) + shorts(sides, 40))
            // 17 ones in a row are an error for wavpack and a number for ffmpeg
            part(10, ByteArray(12_000) { random.nextInt(255).toByte() })
            val frames = 1000
            val head = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put("wvpk".toByteArray()).putInt(24 + body.size()).putShort(0x410).putShort(0)
                .putInt(frames).putInt(0).putInt(frames).putInt(flags).putInt(0).array()
            val file = folder.newFile("noise-$round.wv").apply { writeBytes(head + body.toByteArray()) }
            val expected = ffmpeg(file, strict = false)
            if (expected.size != frames * sides) continue
            open(file) { reader ->
                // the checksum is wrong on purpose
                val stream = LosslessReader::class.java.getDeclaredField("stream").apply { isAccessible = true }.get(reader)
                stream.javaClass.getDeclaredMethod("setChecked", Boolean::class.java).invoke(stream, false)
                assertTrue(reader.info.lossy)
                // once the noise is louder than a file can hold, every decoder overflows in its own way
                val end = expected.indexOfFirst { it shr 32 - bytes * 8 == (1 shl bytes * 8 - 1) - 1 || it == Int.MIN_VALUE }.let { if (it < 0) expected.size else it }
                assertArrayEquals("round $round, terms $terms, flags ${flags.toString(16)}", expected.copyOf(end), reader.rest().copyOf(end))
                compared += end
            }
        }
        assertTrue("only $compared samples were worth it", compared > 50_000)
    }

    @Test fun aCutFilePlaysAndSeeksToItsEnd() {
        val source = samples(200_000, 2, 16)
        val ape = folder.newFile("cut.ape").apply { writeBytes(ApeEncoder(3990, 2000, 16, 2, frameLength = 11_003).encode(low(source, 16))) }
        for ((file, unit) in listOf(ape to 11_003, encode("cut.tta", "tta", "tta", source, 2, AV_SAMPLE_FMT_S16) to 256 * 44_100 / 245)) {
            val bytes = file.readBytes()
            file.writeBytes(bytes.copyOf(bytes.size / 2))
            open(file) { reader ->
                val frames = reader.info.frames.toInt()
                assertTrue("${file.name} $frames", frames in 40_000..150_000 && frames % unit == 0)
                val heard = reader.rest()
                assertEquals(frames * 2, heard.size)
                // only the last part of an ape file can be there by half
                val sure = (if (file == ape) frames - unit else frames) * 2
                assertArrayEquals(file.name, source.copyOf(sure), heard.copyOf(sure))
                reader.seek(180_000)
                assertEquals(0, reader.rest().size)
                reader.seek(sure / 2 - 100L)
                assertArrayEquals(source.copyOfRange(sure - 200, sure), reader.rest(100))
            }
        }
    }

    @Test fun aDamagedPartIsSilentAndTheRestStays() {
        val source = samples(200_000, 2, 16)
        for (file in listOf(encode("a.wv", "wv", "wavpack", source, 2, AV_SAMPLE_FMT_S16P), encode("a.tta", "tta", "tta", source, 2, AV_SAMPLE_FMT_S16))) {
            val bytes = file.readBytes()
            val at = bytes.size / 2
            for (i in at until at + 50) bytes[i] = (bytes[i] + 77).toByte()
            file.writeBytes(bytes)
            val heard = open(file) { it.rest() }
            assertEquals(source.size, heard.size)
            val wrong = heard.indices.filter { heard[it] != source[it] }
            assertTrue(wrong.isNotEmpty() && wrong.all { heard[it] == 0 })
            assertTrue(wrong.last() - wrong.first() < 2 * 48_000)
        }
    }
}
