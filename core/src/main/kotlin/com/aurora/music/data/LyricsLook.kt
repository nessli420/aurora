package com.aurora.music.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.InputStream

object LyricsAlign { const val AUTO = 0; const val LEFT = 1; const val CENTER = 2; const val RIGHT = 3 }

object LyricsFont {
    const val APP = ""
    const val DM_SANS = "dm_sans"
    const val PLUS_JAKARTA_SANS = "plus_jakarta_sans"
    const val MANROPE = "manrope"
    const val SYSTEM = "system"
    const val SERIF = "serif"
    private const val OWN = "file:"

    fun own(file: String) = OWN + file
    fun ownFile(font: String): String? = if (font.startsWith(OWN)) font.removePrefix(OWN) else null
}

// where the lines go: 0 left, 0.5 center, 1 right
fun lyricsSide(align: Int, rightToLeft: Boolean): Float = when (align) {
    LyricsAlign.LEFT -> 0f
    LyricsAlign.CENTER -> .5f
    LyricsAlign.RIGHT -> 1f
    else -> if (rightToLeft) 1f else 0f
}

// a whole song keeps one side, so a line in another language doesn't jump across
fun readsRightToLeft(lines: List<String>): Boolean {
    var right = 0
    var left = 0
    for (line in lines) for (char in line) when (Character.getDirectionality(char)) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> right++
        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> left++
    }
    return right > left
}

// letter spacing tears these scripts apart
private val JOINED = setOf(Character.UnicodeScript.ARABIC, Character.UnicodeScript.SYRIAC, Character.UnicodeScript.DEVANAGARI,
    Character.UnicodeScript.BENGALI, Character.UnicodeScript.GURMUKHI)

fun joinsLetters(text: String): Boolean = text.any { it > '\u05FF' && Character.UnicodeScript.of(it.code) in JOINED }

// the font files someone added for their lyrics
class LyricsFonts(private val folder: File) {
    private val _names by lazy { MutableStateFlow(read()) }
    val names: StateFlow<List<String>> get() = _names

    private fun read() = folder.listFiles().orEmpty().filter { it.isFile && it.extension in ENDINGS }.map { it.name }.sortedBy { it.lowercase() }

    // only listed names, so a restored setting can't point outside the folder
    fun file(name: String): File? = name.takeIf { it in names.value }?.let { File(folder, it) }?.takeIf { it.isFile }

    // null when it isn't a font the platform can open
    @Synchronized
    fun add(name: String, input: InputStream, opens: (File) -> Boolean): String? {
        folder.mkdirs()
        val part = File.createTempFile("font", ".part", folder)
        try {
            var size = 0L
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > MAX_BYTES) return null
                    out.write(buffer, 0, read)
                }
            }
            val ending = part.inputStream().use { ending(it.head(4)) } ?: return null
            if (!opens(part)) return null
            val base = name.substringBeforeLast('.').filterNot { it in "\\/:*?\"<>|" || it.isISOControl() }.trim(' ', '.').take(80).ifBlank { "Font" }
            val target = generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) "$base.$ending" else "$base $it.$ending") }
                .first { !it.exists() || same(it, part) }
            if (!target.exists() && !part.renameTo(target)) return null
            _names.value = read()
            // windows and mac find a file under another casing, and the setting needs the listed one
            return _names.value.run { find { it == target.name } ?: find { it.equals(target.name, ignoreCase = true) } }
        } finally {
            part.delete()
        }
    }

    @Synchronized
    fun remove(name: String) {
        file(name)?.delete()
        _names.value = read()
    }

    private fun same(a: File, b: File) = a.length() == b.length() && a.readBytes().contentEquals(b.readBytes())

    private fun InputStream.head(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var filled = 0
        while (filled < count) { val read = read(bytes, filled, count - filled); if (read < 0) break; filled += read }
        return bytes.copyOf(filled)
    }

    private fun ending(head: ByteArray): String? = when {
        head.contentEquals("OTTO".toByteArray()) -> "otf"
        head.contentEquals(byteArrayOf(0, 1, 0, 0)) || head.contentEquals("true".toByteArray()) -> "ttf"
        else -> null
    }

    companion object {
        const val FOLDER = "lyrics-fonts"
        private const val MAX_BYTES = 64L * 1024 * 1024
        private val ENDINGS = setOf("ttf", "otf")
    }
}
