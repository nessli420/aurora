package com.aurora.music.desktop.audio.decode

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.concurrent.thread

internal object TestAssets {
    private const val RELATIVE = "app/src/androidTest/assets/network"

    val directory: File by lazy {
        System.getProperty("aurora.repo")?.let { File(it, RELATIVE) }
            ?: generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
                .map { File(it, RELATIVE) }
                .firstOrNull { it.isDirectory }
            ?: error("Could not find $RELATIVE")
    }

    fun file(name: String) = File(directory, name)

    fun reference(name: String): ShortArray {
        val buffer = ByteBuffer.wrap(file(name).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(buffer.remaining()).also { buffer.get(it) }
    }
}

internal fun decodeAll(decoder: FfmpegDecoder, blockFrames: Int = 1000): DoubleArray {
    val block = DoubleArray(blockFrames * 2)
    val out = ByteArrayOutputStream()
    val bytes = ByteBuffer.allocate(block.size * 8).order(ByteOrder.LITTLE_ENDIAN)
    while (true) {
        val frames = decoder.read(block)
        if (frames < 0) break
        bytes.clear()
        for (i in 0 until frames * 2) bytes.putDouble(block[i])
        out.write(bytes.array(), 0, frames * 16)
    }
    val all = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer()
    return DoubleArray(all.remaining()).also { all.get(it) }
}

internal fun toPcm16(sample: Double): Int = Math.round(sample * 32768).toInt().coerceIn(-32768, 32767)

internal fun wavBytes(rate: Int, channels: Int, bits: Int, frames: Int, float: Boolean = false, sample: (Int, Int) -> Number): ByteArray {
    val width = bits / 8
    val data = frames * channels * width
    val buffer = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
    buffer.putShort((if (float) 3 else 1).toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * width)
    buffer.putShort((channels * width).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(data)
    repeat(frames) { frame ->
        repeat(channels) { channel ->
            val value = sample(frame, channel)
            when {
                float -> buffer.putFloat(value.toFloat())
                bits == 16 -> buffer.putShort(value.toInt().toShort())
                bits == 24 -> value.toInt().let { buffer.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
                else -> buffer.putInt(value.toInt())
            }
        }
    }
    return buffer.array()
}

internal fun png(): ByteArray = ByteArrayOutputStream().also {
    ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, 0xff3366) }, "png", it)
}.toByteArray()

internal fun taggedMp3(mp3: ByteArray, cover: ByteArray): ByteArray {
    val audio = if (String(mp3, 0, 3) == "ID3") mp3.copyOfRange(10 + unsyncsafe(mp3, 6), mp3.size) else mp3
    fun text(value: String) = byteArrayOf(3) + value.toByteArray()
    val frames = listOf(
        "TIT2" to text("Gapless ü 音"),
        "TPE1" to text("Aurora Artist"),
        "TALB" to text("Aurora Album"),
        "TPE2" to text("Various Artists"),
        "TRCK" to text("3/12"),
        "TPOS" to text("2/2"),
        "TDRC" to text("2024"),
        "TCON" to text("Ambient"),
        "TXXX" to text("REPLAYGAIN_TRACK_GAIN") + byteArrayOf(0) + "-6.20 dB".toByteArray(),
        "TXXX" to text("REPLAYGAIN_ALBUM_GAIN") + byteArrayOf(0) + "+1,5 dB".toByteArray(),
        "TXXX" to text("REPLAYGAIN_TRACK_PEAK") + byteArrayOf(0) + "0.988831".toByteArray(),
        "APIC" to byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + cover,
    )
    val body = ByteArrayOutputStream()
    for ((id, data) in frames) {
        body.write(id.toByteArray())
        body.write(syncsafe(data.size))
        body.write(byteArrayOf(0, 0))
        body.write(data)
    }
    return "ID3".toByteArray() + byteArrayOf(4, 0, 0) + syncsafe(body.size()) + body.toByteArray() + audio
}

internal fun taggedFlac(flac: ByteArray, comments: List<String>, cover: ByteArray): ByteArray {
    check(String(flac, 0, 4) == "fLaC")
    val blocks = mutableListOf<Pair<Int, ByteArray>>()
    var position = 4
    while (true) {
        val header = flac[position].toInt()
        val length = (flac[position + 1].toInt() and 0xff shl 16) or (flac[position + 2].toInt() and 0xff shl 8) or (flac[position + 3].toInt() and 0xff)
        blocks += (header and 0x7f) to flac.copyOfRange(position + 4, position + 4 + length)
        position += 4 + length
        if (header and 0x80 != 0) break
    }
    val vorbis = ByteBuffer.allocate(8 + "aurora".length + comments.sumOf { 4 + it.toByteArray().size }).order(ByteOrder.LITTLE_ENDIAN)
    vorbis.putInt("aurora".length).put("aurora".toByteArray()).putInt(comments.size)
    comments.forEach { vorbis.putInt(it.toByteArray().size).put(it.toByteArray()) }
    val picture = ByteBuffer.allocate(32 + "image/png".length + cover.size)
    picture.putInt(3).putInt("image/png".length).put("image/png".toByteArray()).putInt(0)
    picture.putInt(2).putInt(2).putInt(24).putInt(0).putInt(cover.size).put(cover)
    val kept = blocks.filter { it.first != 4 && it.first != 6 } + listOf(4 to vorbis.array(), 6 to picture.array())
    val out = ByteArrayOutputStream()
    out.write("fLaC".toByteArray())
    kept.forEachIndexed { index, (type, data) ->
        out.write(type or (if (index == kept.lastIndex) 0x80 else 0))
        out.write(byteArrayOf((data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte()))
        out.write(data)
    }
    out.write(flac, position, flac.size - position)
    return out.toByteArray()
}

private fun syncsafe(n: Int) = byteArrayOf((n shr 21 and 0x7f).toByte(), (n shr 14 and 0x7f).toByte(), (n shr 7 and 0x7f).toByte(), (n and 0x7f).toByte())

private fun unsyncsafe(bytes: ByteArray, offset: Int) = (0 until 4).fold(0) { acc, i -> acc shl 7 or (bytes[offset + i].toInt() and 0x7f) }

internal class TestServer(private val handler: (HttpExchange) -> Unit) : AutoCloseable {
    private val executor: ExecutorService = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            runCatching { handler(exchange) }
            exchange.close()
        }
        executor = this@TestServer.executor
        start()
    }

    val base: String get() = "http://127.0.0.1:${server.address.port}"

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}

/** Answers every connection with whatever bytes the test writes, broken ones too; the request comes as its header lines. */
internal class RawServer(private val answer: (String, OutputStream) -> Unit) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) {
                    client.use {
                        val lines = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val request = generateSequence { lines.readLine() }.takeWhile { line -> line.isNotEmpty() }.joinToString("\n")
                        runCatching { answer(request, it.getOutputStream()) }
                    }
                }
            }
        }
    }

    val base: String get() = "http://127.0.0.1:${socket.localPort}"

    override fun close() = socket.close()
}

/** Audio in which every frame says at which millisecond it belongs, counted from one. */
internal fun markedWav(ms: Int): ByteArray = wavBytes(48_000, 2, 16, ms * 48) { frame, _ -> frame / 48 + 1 }

/** Like a file server, with ranges; [until] is where the connection breaks off, [pauseAt] where it takes a break. */
internal fun OutputStream.sendFile(request: String, body: ByteArray, until: Int = body.size, pauseAt: Int = 0, pause: () -> Unit = {}) {
    val from = Regex("(?im)^range: bytes=(\\d+)-").find(request)?.groupValues?.get(1)?.toInt() ?: 0
    val status = if (from == 0) "200 OK" else "206 Partial Content\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}"
    write("HTTP/1.1 $status\r\nAccept-Ranges: bytes\r\nContent-Length: ${body.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
    if (pauseAt > from) {
        write(body, from, pauseAt - from)
        flush()
        pause()
    }
    val next = maxOf(from, pauseAt)
    if (until > next) write(body, next, until - next)
}

/** Like a server that transcodes: no length, and a range is ignored. */
internal fun OutputStream.sendTranscode(body: ByteArray, pauseAt: Int = 0, pause: () -> Unit = {}) {
    write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
    fun chunk(from: Int, to: Int) {
        write("${(to - from).toString(16)}\r\n".toByteArray())
        write(body, from, to - from)
        write("\r\n".toByteArray())
        flush()
    }
    if (pauseAt > 0) {
        chunk(0, pauseAt)
        pause()
    }
    chunk(pauseAt, body.size)
    write("0\r\n\r\n".toByteArray())
}

internal fun OutputStream.sendStatus(status: String) = write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())

/** A playlist of mp3 pieces, silent and sounding ones in turn, each four seconds long and served as /0.mp3, /1.mp3 and so on. */
internal class PiecePlaylist(private val pieces: Int, declaredSeconds: Double = 4.008) {
    // an mpeg frame of 24 ms whose side information is all zero holds silence
    private val silent = ByteArrayOutputStream().also { out ->
        val frame = ByteArray(384).also { it[0] = 0xff.toByte(); it[1] = 0xfb.toByte(); it[2] = 0x94.toByte() }
        repeat(167) { out.write(frame) }
    }.toByteArray()
    private val sounding = TestAssets.file("gapless.mp3").readBytes().let { mp3 ->
        ByteArrayOutputStream().also { out -> repeat(17) { out.write(mp3) } }.toByteArray()
    }
    val text = buildString {
        appendLine("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:${declaredSeconds.toInt() + 1}\n#EXT-X-PLAYLIST-TYPE:VOD")
        repeat(pieces) { appendLine("#EXTINF:$declaredSeconds,\n$it.mp3") }
        appendLine("#EXT-X-ENDLIST")
    }.toByteArray()

    fun answer(path: String): ByteArray = if (path.endsWith(".m3u8")) text else if (piece(path) % 2 == 0) silent else sounding

    fun piece(path: String): Int = path.substringAfterLast('/').substringBefore('.').toIntOrNull() ?: -1
}
