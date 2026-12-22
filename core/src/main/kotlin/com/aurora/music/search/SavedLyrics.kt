package com.aurora.music.search

import com.aurora.music.data.FileLyrics
import com.aurora.music.data.Lyrics
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// a song the words were found in, and the line that has them
data class LyricMatch(val title: String, val artist: String, val line: String)

// lyrics this device has already seen: those in your files, and those shown in the player. kept so they can be searched
class SavedLyrics(private val file: File, private val pauseMs: Long = 5) {
    private class Entry(val title: String, val artist: String, val stamp: String, val lines: List<String>) {
        private val starts = IntArray(lines.size)
        // every word after a space and no line breaks: a match is held to the start of a word, and people don't type where a line ends
        val plain: String = buildString {
            lines.forEachIndexed { i, line -> starts[i] = length; SearchText.words(line).forEach { append(' ').append(it) } }
        }
        fun lineAt(at: Int): String = lines[starts.binarySearch(at).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)]
        fun bestLine(words: List<String>): String = lines.maxByOrNull { line -> SearchText.words(line).let { own -> words.count { w -> own.any { it.startsWith(w) } } } }.orEmpty()
    }

    private var entries: LinkedHashMap<String, Entry>? = null
    private val changes = MutableStateFlow(0)
    // moves on when a file scan brings in more
    val version: StateFlow<Int> get() = changes

    private fun key(title: String, artist: String) = TrackMatch.key(artist, title)

    @Synchronized private fun loaded(): LinkedHashMap<String, Entry> = entries ?: LinkedHashMap<String, Entry>().also { map ->
        var rows = 0
        try {
            if (file.isFile) file.forEachLine { row ->
                rows++
                val cells = row.split('\t')
                if (cells.size == 4) map[key(cells[0], cells[1])] = Entry(cells[0], cells[1], cells[2], cells[3].split(BREAK).filter { it.isNotEmpty() })
            }
        } catch (_: IOException) { }
        entries = map
        // newer rows replace older ones, which leaves the file longer than what it says
        if (rows > map.size + SPARE_ROWS) rewrite(map)
    }

    private fun rewrite(map: Map<String, Entry>) = try {
        val fresh = File(file.path + ".new")
        fresh.bufferedWriter().use { out -> map.values.forEach { out.append(row(it)).append('\n') } }
        if (!fresh.renameTo(file)) { file.delete(); fresh.renameTo(file) } else true
    } catch (_: IOException) { false }

    private fun row(e: Entry) = listOf(e.title, e.artist, e.stamp, e.lines.joinToString(BREAK.toString())).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ') }

    private fun lines(lyrics: Lyrics?): List<String> {
        var room = MOST_LETTERS
        // a chorus is only worth keeping once
        return lyrics?.lines.orEmpty().map { it.displayText.replace(BREAK, ' ').trim() }.filter { it.isNotEmpty() }.distinct().takeWhile { room -= it.length; room > 0 }
    }

    fun add(song: Song, lyrics: Lyrics) = put(song, lines(lyrics), "")

    @Synchronized private fun put(song: Song, lines: List<String>, stamp: String) {
        if (song.title.isBlank()) return
        val title = song.title.clean(); val artist = song.artist.clean()
        val map = loaded()
        val key = key(title, artist)
        val old = map[key]
        val entry = when {
            old == null -> Entry(title, artist, stamp, lines)
            // a file without lyrics says nothing about those found online
            lines.isEmpty() -> if (old.stamp == stamp) return else Entry(title, artist, stamp, old.lines)
            old.lines == lines && (stamp.isEmpty() || old.stamp == stamp) -> return
            else -> Entry(title, artist, stamp.ifEmpty { old.stamp }, lines)
        }
        map[key] = entry
        try {
            file.parentFile?.mkdirs()
            file.appendText(row(entry) + "\n")
        } catch (_: IOException) { }
    }

    private fun String.clean() = replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun bytes(): Long = file.length()
    @Synchronized fun clear() { entries = null; file.delete() }

    // reads the lyrics inside or beside your own files once, a little at a time; a changed file is read again
    suspend fun scan(songs: List<Song>) = withContext(Dispatchers.IO) {
        var added = 0
        // the album version and the one on a compilation share an entry, so they are looked at together
        for (copies in songs.groupBy { key(it.title.clean(), it.artist.clean()) }.values) {
            currentCoroutineContext().ensureActive()
            val files = copies.mapNotNull(FileLyrics::fileOf)
            if (files.isEmpty()) continue
            val stamp = files.joinToString("+") { "${it.path.hashCode()}:${it.lastModified()}:${File(it.parentFile, it.nameWithoutExtension + ".lrc").lastModified()}" }
            val song = copies.first()
            if (synchronized(this@SavedLyrics) { loaded()[key(song.title.clean(), song.artist.clean())]?.stamp } == stamp) continue
            val lines = files.firstNotNullOfOrNull { file -> lines(runCatching { FileLyrics.read(file) }.getOrNull()).takeIf { it.isNotEmpty() } }.orEmpty()
            put(song, lines, stamp)
            if (lines.isNotEmpty()) added++
            delay(pauseMs)
        }
        if (added > 0) changes.value++
    }

    // the words in a row first; songs that merely hold all of them only fill in, when [scattered] is set and that finds little
    fun find(phrase: String, scattered: Boolean = true, limit: Int = 60): List<LyricMatch> {
        val words = SearchText.words(phrase)
        if (words.isEmpty()) return emptyList()
        val typed = begun(words[0]) + words.drop(1).joinToString("") { " $it" }
        val all = synchronized(this) { loaded().values.filter { it.lines.isNotEmpty() } }
        val out = ArrayList<LyricMatch>()
        val seen = HashSet<Entry>()
        for (entry in all) {
            if (out.size >= limit) break
            val at = entry.plain.indexOf(typed)
            if (at < 0) continue
            seen += entry
            out += LyricMatch(entry.title, entry.artist, entry.lineAt(at))
        }
        if (scattered && words.size >= 3 && out.size < 5) {
            // the longest first, which the fewest have
            val starts = words.sortedByDescending { it.length }.map(::begun)
            for (entry in all) {
                if (out.size >= limit) break
                if (entry in seen || starts.any { it !in entry.plain }) continue
                out += LyricMatch(entry.title, entry.artist, entry.bestLine(words))
            }
        }
        return out
    }

    // a match is held to the start of a word, except where a whole line is written without a space
    private fun begun(word: String): String = when (Character.UnicodeScript.of(word.codePointAt(0))) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR -> word
        else -> " $word"
    }

    private companion object {
        const val BREAK = '\u0001'
        const val MOST_LETTERS = 6_000
        const val SPARE_ROWS = 500
    }
}
