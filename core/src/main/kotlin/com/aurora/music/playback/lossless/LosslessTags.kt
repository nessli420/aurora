package com.aurora.music.playback.lossless

/** Text by its ape name, such as TITLE or ALBUM ARTIST, and the id3 tags of the file as they are. */
class LosslessTags(val texts: Map<String, String>, val id3: List<ByteArray>) {
    companion object {
        private const val MAX_TEXT = 4096L
        private const val MAX_ID3 = 32L shl 20
        private const val MAX_ITEMS = 512

        /** Reads what is there and never fails for what is damaged. */
        fun read(source: ByteSource): LosslessTags {
            val texts = HashMap<String, String>()
            val id3 = ArrayList<ByteArray>()
            runCatching { chunksOrHead(source, texts, id3) }
            runCatching { tail(source, texts) }
            return LosslessTags(texts, id3)
        }

        private fun chunksOrHead(source: ByteSource, texts: MutableMap<String, String>, id3: MutableList<ByteArray>) {
            val start = LosslessFormats.start(source)
            if (start in 1..MAX_ID3) id3 += source.bytes(0, start.toInt())
            if (start < 0 || source.bytes(start, 4).text(0, 4) != "FORM") return
            val chunks = AiffChunks(source, start)
            while (true) {
                val chunk = chunks.next() ?: return
                when (chunk.id) {
                    "NAME" -> text(source, chunk, "TITLE", texts)
                    "AUTH" -> text(source, chunk, "ARTIST", texts)
                    "ANNO" -> text(source, chunk, "COMMENT", texts)
                    "ID3 ", "id3 " -> if (chunk.size in 10..MAX_ID3) id3 += source.bytes(chunk.at, chunk.size.toInt())
                }
            }
        }

        private fun text(source: ByteSource, chunk: AiffChunk, name: String, texts: MutableMap<String, String>) {
            if (chunk.size !in 1..MAX_TEXT) return
            put(texts, name, decoded(source.bytes(chunk.at, chunk.size.toInt())))
        }

        // the format speaks of ascii, programs write utf-8 or latin
        private fun decoded(bytes: ByteArray): String =
            String(bytes, Charsets.UTF_8).let { if ('\uFFFD' in it) String(bytes, Charsets.ISO_8859_1) else it }

        private fun put(texts: MutableMap<String, String>, name: String, value: String) {
            // several values of one item are parted by zeros
            val clean = value.trim('\u0000', ' ', '\r', '\n').replace("\u0000", ", ")
            if (clean.isNotEmpty()) texts.putIfAbsent(name, clean)
        }

        private fun tail(source: ByteSource, texts: MutableMap<String, String>) {
            val old = if (source.length >= 128) source.bytes(source.length - 128, 128).takeIf { it.text(0, 3) == "TAG" } else null
            val end = source.length - if (old != null) 128 else 0
            if (end >= 32) {
                val foot = source.bytes(end - 32, 32)
                val length = foot.leLong(12)
                if (foot.text(0, 8) == "APETAGEX" && length in 32..end) items(source, end - length, end - 32, minOf(foot.leLong(16), MAX_ITEMS.toLong()).toInt(), texts)
            }
            if (old == null) return
            put(texts, "TITLE", old.text(3, 30)); put(texts, "ARTIST", old.text(33, 30)); put(texts, "ALBUM", old.text(63, 30)); put(texts, "YEAR", old.text(93, 4))
            if (old[125] == 0.toByte() && old[126] != 0.toByte()) put(texts, "TRACK", old.u8(126).toString())
        }

        private fun items(source: ByteSource, start: Long, end: Long, count: Int, texts: MutableMap<String, String>) {
            var at = start
            repeat(count) {
                if (at + 9 > end) return
                val head = source.bytes(at, minOf(264L, end - at).toInt())
                val size = head.leLong(0)
                val name = (8 until head.size).firstOrNull { head[it] == 0.toByte() } ?: return
                at += name + 1
                // the kind of item, zero is text
                if (head.le32(4) shr 1 and 3 == 0 && size <= MAX_TEXT && at + size <= end)
                    put(texts, head.text(8, name - 8).uppercase(), String(source.bytes(at, size.toInt()), Charsets.UTF_8))
                at += size
            }
        }
    }
}
