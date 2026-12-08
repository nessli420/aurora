package com.aurora.music.data

/** The song a radio station says it is playing, read from the stream's own titles. */
data class RadioNowPlaying(val title: String, val artist: String = "") {
    /** The search that finds this song in the library or a catalogue. */
    val query: String get() = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")

    companion object {
        /**
         * Reads a stream title (an ICY StreamTitle, or the title and artist tags of HLS or Ogg streams).
         * Stations mostly write "Artist - Title". Returns null for nothing, the station's own name or a bare jingle marker,
         * so the player goes back to showing the station.
         */
        fun parse(title: String?, artist: String? = null, station: String = ""): RadioNowPlaying? {
            val name = clean(title)
            val by = clean(artist)
            if (name.isEmpty() || name.equals(station.trim(), ignoreCase = true) || name.all { !it.isLetterOrDigit() }) return null
            if (by.isNotEmpty()) return RadioNowPlaying(name, by)
            val split = SEPARATORS.firstNotNullOfOrNull { sep -> name.indexOf(sep).takeIf { it > 0 }?.let { it to sep } }
                ?: return RadioNowPlaying(name)
            val (at, sep) = split
            val left = clean(name.substring(0, at))
            val right = clean(name.substring(at + sep.length))
            if (left.isEmpty() || right.isEmpty()) return RadioNowPlaying(name)
            return RadioNowPlaying(right, left)
        }

        private val SEPARATORS = listOf(" - ", " – ", " — ", " ~ ")

        private fun clean(text: String?): String =
            text.orEmpty().replace('\u0000', ' ').trim().trim('\'', '"').trim().replace(WHITESPACE, " ")

        private val WHITESPACE = Regex("\\s+")
    }
}
