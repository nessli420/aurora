package com.aurora.music.playback.loudness

import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Locale

/** Reads only the replaygain tags of a file, for systems whose own media library leaves them out. */
object GainTagReader {
    private const val MAX_TEXT = 4096
    private const val MAX_BLOCK = 1 shl 20
    private const val MAX_ITEMS = 10_000
    private const val R128_TO_REPLAYGAIN_DB = 5f

    /** null when the file says nothing about its level. */
    fun read(channel: SeekableByteChannel): GainTags? {
        val found = Found()
        try { file(Source(channel), found) } catch (_: EOFException) {} catch (_: IOException) {} catch (_: IllegalArgumentException) {}
        return found.tags()
    }

    private class Found {
        private val values = HashMap<String, String>()
        fun add(key: String, value: String) {
            val name = key.trim().lowercase(Locale.ROOT)
            if (name.startsWith("replaygain_") || name.startsWith("r128_")) values.putIfAbsent(name, value.trim())
        }
        fun tags(): GainTags? {
            val track = gain("replaygain_track_gain") ?: r128("r128_track_gain")
            val album = gain("replaygain_album_gain") ?: r128("r128_album_gain")
            return GainTags(track, album, peak("replaygain_track_peak"), peak("replaygain_album_peak")).takeIf { it.known }
        }
        private fun number(key: String) = values[key]?.replace(',', '.')?.let { NUMBER.find(it)?.value?.toFloatOrNull() }?.takeIf(Float::isFinite)
        private fun gain(key: String) = number(key)?.takeIf { it in -60f..60f }
        private fun peak(key: String) = number(key)?.takeIf { it > 0 && it <= 16 }
        // measured against -23 lufs in 1/256 db
        private fun r128(key: String) = values[key]?.toIntOrNull()?.takeIf { it in -32768..32767 }?.let { it / 256f + R128_TO_REPLAYGAIN_DB }
    }
    private val NUMBER = Regex("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?")

    private class Source(private val channel: SeekableByteChannel) {
        val size: Long = channel.size()
        fun bytes(at: Long, count: Int): ByteArray {
            if (at < 0 || count < 0 || at + count > size) throw EOFException()
            val out = ByteBuffer.allocate(count)
            channel.position(at)
            while (out.hasRemaining()) if (channel.read(out) <= 0) throw EOFException()
            return out.array()
        }
        fun text(at: Long, count: Int) = String(bytes(at, count), Charsets.ISO_8859_1)
        fun big(at: Long, count: Int) = bytes(at, count).big(0, count)
        fun little(at: Long, count: Int) = bytes(at, count).little(0, count)
    }

    private fun ByteArray.big(at: Int, count: Int): Long { var v = 0L; for (i in 0 until count) v = v shl 8 or (this[at + i].toLong() and 255); return v }
    private fun ByteArray.little(at: Int, count: Int): Long { var v = 0L; for (i in count - 1 downTo 0) v = v shl 8 or (this[at + i].toLong() and 255); return v }
    private fun ByteArray.synchsafe(at: Int): Int { var v = 0; for (i in 0 until 4) v = v shl 7 or (this[at + i].toInt() and 127); return v }

    private fun file(source: Source, found: Found) {
        if (source.size < 12) return
        var start = 0L
        while (source.size - start >= 12 && source.text(start, 3) == "ID3") start = id3(source, start, found)
        if (source.size - start < 12) return
        val head = source.text(start, 12)
        when {
            head.startsWith("fLaC") -> flac(source, start + 4, found)
            head.startsWith("OggS") -> ogg(source, start, found)
            head.startsWith("DSD ") -> source.little(start + 20, 8).let { if (it > 0) id3(source, it, found) }
            head.startsWith("FRM8") -> chunks(source, start + 16, 8, big = true, found)
            head.startsWith("RIFF") || head.startsWith("RF64") -> chunks(source, start + 12, 4, big = false, found)
            head.startsWith("FORM") -> chunks(source, start + 12, 4, big = true, found)
            head.substring(4, 8) == "ftyp" -> atoms(source, start, source.size, found)
        }
        ape(source, found)
    }

    private fun flac(source: Source, from: Long, found: Found) {
        var at = from
        repeat(MAX_ITEMS) {
            val head = source.bytes(at, 4)
            val length = head.big(1, 3).toInt()
            if (head[0].toInt() and 127 == 4) return comments(source, at + 4, at + 4 + length, found)
            if (head[0].toInt() < 0) return
            at += 4 + length
        }
    }

    // big pictures are stepped over, not read
    private fun comments(source: Source, from: Long, end: Long, found: Found) {
        var at = from + 4 + source.little(from, 4)
        val count = source.little(at, 4); at += 4
        for (i in 0 until count) {
            if (at + 4 > end || i > MAX_ITEMS) return
            val length = source.little(at, 4); at += 4
            if (length <= MAX_TEXT && at + length <= end) comment(source.bytes(at, length.toInt()), found)
            at += length
        }
    }
    private fun comment(bytes: ByteArray, found: Found) {
        val text = String(bytes, Charsets.UTF_8); val split = text.indexOf('=')
        if (split > 0) found.add(text.substring(0, split), text.substring(split + 1))
    }

    /** Vorbis, opus and flac in ogg keep their comments in the second packet of their stream. */
    private fun ogg(source: Source, from: Long, found: Found) {
        var at = from; var packet = 0; var serial = -1L
        val kept = java.io.ByteArrayOutputStream()
        repeat(MAX_ITEMS) {
            val head = source.bytes(at, 27)
            if (String(head, 0, 4, Charsets.ISO_8859_1) != "OggS") return
            val laces = source.bytes(at + 27, head[26].toInt() and 255)
            var body = at + 27 + laces.size
            val mine = serial < 0 || head.little(14, 4) == serial
            if (serial < 0) serial = head.little(14, 4)
            for (lace in laces) {
                val length = lace.toInt() and 255
                // comments come before their picture in practice, what lies past the limit is not needed
                if (mine && packet == 1 && kept.size() < MAX_BLOCK) kept.write(source.bytes(body, length))
                body += length
                if (mine && length < 255 && packet++ == 1) return packetComments(kept.toByteArray(), found)
            }
            if (kept.size() >= MAX_BLOCK) return packetComments(kept.toByteArray(), found)
            at = body
        }
    }
    private fun packetComments(packet: ByteArray, found: Found) {
        fun starts(text: String) = packet.size > text.length && text.indices.all { packet[it].toInt() == text[it].code }
        var at = if (starts("\u0003vorbis")) 7 else if (starts("OpusTags")) 8 else if (packet.size > 4 && packet[0].toInt() and 127 == 4) 4 else return
        fun number(): Long { if (at + 4 > packet.size) throw EOFException(); return packet.little(at, 4).also { at += 4 } }
        fun skip(length: Long) { if (at + length > packet.size) throw EOFException(); at += length.toInt() }
        skip(number())
        for (i in 0 until number()) {
            val length = number(); val from = at
            skip(length)
            if (length <= MAX_TEXT) comment(packet.copyOfRange(from, at), found)
        }
    }

    /** Returns where the tag ends. */
    private fun id3(source: Source, from: Long, found: Found): Long {
        val head = source.bytes(from, 10)
        if (String(head, 0, 3, Charsets.ISO_8859_1) != "ID3") return source.size
        val version = head[3].toInt(); val flags = head[5].toInt() and 255
        val length = head.synchsafe(6)
        val end = from + 10 + length + if (version == 4 && flags and 16 != 0) 10 else 0
        if (version !in 2..4) return end
        // the older ones hide sync bytes in the whole tag at once
        val whole = if (flags and 128 != 0 && version < 4) plain(source.bytes(from + 10, minOf(length, MAX_BLOCK * 32))) else null
        val limit = whole?.size?.toLong() ?: length.toLong()
        fun part(at: Long, count: Int): ByteArray =
            if (whole == null) source.bytes(from + 10 + at, count) else if (at + count > whole.size) throw EOFException() else whole.copyOfRange(at.toInt(), at.toInt() + count)
        var at = 0L
        if (flags and 64 != 0 && version > 2) at = part(0, 4).let { if (version == 4) it.synchsafe(0).toLong() else 4 + it.big(0, 4) }
        val short = version == 2
        val size = if (short) 6 else 10
        try {
            var frames = 0
            while (at + size <= limit && frames++ < MAX_ITEMS) {
                val frame = part(at, size)
                if (frame[0].toInt() == 0) break
                val name = String(frame, 0, if (short) 3 else 4, Charsets.ISO_8859_1)
                val count = when { short -> frame.big(3, 3); version == 4 -> frame.synchsafe(4).toLong(); else -> frame.big(4, 4) }
                at += size
                if (at + count > limit) break
                if ((name == "TXXX" || name == "TXX") && count in 2..MAX_TEXT) {
                    val marks = if (short) 0 else frame[9].toInt()
                    var body = part(at, count.toInt())
                    // compressed and encrypted ones are left alone
                    if (marks and (if (version == 4) 12 else 192) == 0) {
                        if (version == 4 && marks and 1 != 0) body = body.copyOfRange(minOf(4, body.size), body.size)
                        if (version == 4 && marks and 2 != 0) body = plain(body)
                        userText(body, found)
                    }
                }
                at += count
            }
        } catch (_: EOFException) {}
        return end
    }
    private fun plain(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size); var count = 0; var i = 0
        while (i < bytes.size) { out[count++] = bytes[i]; if (bytes[i].toInt() == -1 && i + 1 < bytes.size && bytes[i + 1].toInt() == 0) i++; i++ }
        return out.copyOf(count)
    }
    private fun userText(body: ByteArray, found: Found) {
        if (body.isEmpty()) return
        val charset = when (body[0].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        val parts = String(body, 1, body.size - 1, charset).split('\u0000').map { it.trim('\uFEFF', '\uFFFE') }
        if (parts.size > 1) found.add(parts[0], parts[1])
    }

    private fun chunks(source: Source, from: Long, sizeBytes: Int, big: Boolean, found: Found) {
        var at = from
        repeat(MAX_ITEMS) {
            if (at + 4 + sizeBytes > source.size) return
            val name = source.text(at, 4)
            val length = if (big) source.big(at + 4, sizeBytes) else source.little(at + 4, sizeBytes)
            at += 4 + sizeBytes
            if (name.trim().equals("ID3", ignoreCase = true)) { id3(source, at, found); return }
            if (length < 0) return
            at += length + (length and 1)
        }
    }

    private val CONTAINERS = setOf("moov", "udta", "meta", "ilst")
    private fun atoms(source: Source, from: Long, end: Long, found: Found, depth: Int = 0) {
        var at = from; var count = 0
        while (at + 8 <= end && count++ < MAX_ITEMS) {
            val head = source.bytes(at, 8)
            var length = head.big(0, 4); var body = at + 8
            val name = String(head, 4, 4, Charsets.ISO_8859_1)
            if (length == 1L) { length = source.big(body, 8); body += 8 } else if (length == 0L) length = end - at
            if (length < body - at || at + length > end) return
            if (name == "----") freeform(source, body, at + length, found)
            else if (name in CONTAINERS && depth < 6) {
                // meta has a version in front, but not in files by quicktime
                val inner = if (name == "meta" && source.text(body + 4, 4) != "hdlr") body + 4 else body
                atoms(source, inner, at + length, found, depth + 1)
            }
            at += length
        }
    }
    private fun freeform(source: Source, from: Long, end: Long, found: Found) {
        var at = from; var name = ""
        while (at + 8 <= end) {
            val length = source.big(at, 4)
            if (length < 8 || at + length > end) return
            val kind = source.text(at + 4, 4)
            val skip = if (kind == "data") 16 else 12
            if (length in skip..MAX_TEXT.toLong()) {
                if (kind == "name") name = String(source.bytes(at + skip, (length - skip).toInt()), Charsets.UTF_8)
                if (kind == "data" && name.isNotEmpty()) return found.add(name, String(source.bytes(at + skip, (length - skip).toInt()), Charsets.UTF_8))
            }
            at += length
        }
    }

    private fun ape(source: Source, found: Found) {
        // an old id3 tag of 128 bytes may lie behind it
        val end = longArrayOf(source.size, source.size - 128).firstOrNull { it >= 32 && source.text(it - 32, 8) == "APETAGEX" } ?: return
        val foot = source.bytes(end - 32, 32)
        val length = foot.little(12, 4); val count = foot.little(16, 4)
        var at = end - length
        if (length < 32 || at < 0) return
        for (i in 0 until minOf(count, MAX_ITEMS.toLong())) {
            if (at + 9 > end - 32) return
            val size = source.little(at, 4)
            val key = source.bytes(at + 8, minOf(256L, end - 32 - at - 8).toInt()).let { bytes -> String(bytes, 0, bytes.indexOf(0.toByte()).also { if (it < 1) return }, Charsets.ISO_8859_1) }
            at += 9 + key.length
            if (size <= MAX_TEXT && at + size <= end) found.add(key, String(source.bytes(at, size.toInt()), Charsets.UTF_8))
            at += size
        }
    }
}
