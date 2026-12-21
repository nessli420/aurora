package com.aurora.music.data

/** Where a short preview starts so it plays the part of a song people know it by. */
object PreviewWindow {
    const val LENGTH_MS = 30_000L

    // room for the fade in before the first word
    private const val LEAD_IN_MS = 800L

    /** The chorus when synced lyrics show one, otherwise two fifths in, past most intros and first verses. */
    fun startMs(durationMs: Long, lyrics: Lyrics? = null): Long {
        val latest = (durationMs - LENGTH_MS).coerceAtLeast(0)
        val start = lyrics?.takeIf { it.synced }?.let { chorusMs(it.lines, latest) } ?: (durationMs * 2 / 5)
        return start.coerceIn(0, latest)
    }

    // a chorus is the stretch with the most different lines that come back later in the song
    private fun chorusMs(lines: List<LyricLine>, latest: Long): Long? {
        val sung = lines.map { it.startMs to key(it.displayText) }.filter { it.second.length > 3 }
        val times = sung.groupingBy { it.second }.eachCount()
        var best: Long? = null
        var bestScore = 0
        for ((i, line) in sung.withIndex()) {
            val (start, text) = line
            if (times.getValue(text) < 2 || start > latest + LEAD_IN_MS) continue
            val heard = sung.subList(i, sung.size).takeWhile { it.first < start + LENGTH_MS }.map { it.second }.toSet()
            val repeated = heard.filter { times.getValue(it) > 1 }
            if (repeated.size < 2) continue
            // the line that opens the chorus beats one halfway through it
            val opens = i == 0 || times.getValue(sung[i - 1].second) < 2
            val score = repeated.sumOf { minOf(times.getValue(it), 4) } * 2 + if (opens) 1 else 0
            if (score > bestScore) { bestScore = score; best = start - LEAD_IN_MS }
        }
        return best
    }

    private fun key(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
}
