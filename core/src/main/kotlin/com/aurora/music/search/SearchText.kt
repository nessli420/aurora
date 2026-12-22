package com.aurora.music.search

import java.text.Normalizer
import java.util.Locale

// what typed text and names are compared by: lowercase, without accents or punctuation
object SearchText {
    private val LETTERS = mapOf('ø' to "o", 'ł' to "l", 'đ' to "d", 'ð' to "d", 'þ' to "th", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ı' to "i", 'ħ' to "h", 'ŋ' to "n",
        // persian and urdu type yeh and kaf as letters of their own; tags often have the arabic ones
        '\u06CC' to "\u064A", '\u06A9' to "\u0643")
    private const val APOSTROPHES = "'’‘ʼ`´′"
    // korean is compared by the letters it is typed with: until the next one comes, a syllable ends in what may start the next
    private val VOWELS = jamo("ㅏ ㅐ ㅑ ㅒ ㅓ ㅔ ㅕ ㅖ ㅗ ㅗㅏ ㅗㅐ ㅗㅣ ㅛ ㅜ ㅜㅓ ㅜㅔ ㅜㅣ ㅠ ㅡ ㅡㅣ ㅣ")
    private val ENDINGS = jamo(" ㄱ ㄲ ㄱㅅ ㄴ ㄴㅈ ㄴㅎ ㄷ ㄹ ㄹㄱ ㄹㅁ ㄹㅂ ㄹㅅ ㄹㅌ ㄹㅍ ㄹㅎ ㅁ ㅂ ㅂㅅ ㅅ ㅆ ㅇ ㅈ ㅊ ㅋ ㅌ ㅍ ㅎ")
    private fun jamo(letters: String): List<String> = Normalizer.normalize(letters, Normalizer.Form.NFKC).split(' ')

    fun words(text: String): List<String> = chunks(text).flatten()

    // the words of each piece between spaces, so "ac/dc" stays known as one piece of two words
    fun chunks(text: String): List<List<String>> {
        val plain = fold(text)
        val out = ArrayList<List<String>>()
        for (chunk in plain.split(' ')) if (chunk.isNotEmpty()) {
            val parts = parts(chunk)
            if (parts.isNotEmpty()) out += parts
        }
        // "÷" or "+" is a whole title made of nothing else
        if (out.isEmpty() && plain.isNotBlank()) out += plain.split(' ').filter { it.isNotEmpty() }.map { listOf(it) }
        return out
    }

    // a word made of nothing but signs, such as the dash between two names
    internal fun isSign(word: String): Boolean = parts(word).isEmpty()

    private fun parts(chunk: String): List<String> {
        if (chunk.all { it in 'a'..'z' || it in '0'..'9' }) return listOf(chunk)
        val out = ArrayList<String>(2)
        var start = -1
        var i = 0
        while (i < chunk.length) {
            val cp = chunk.codePointAt(i)
            // indic vowel signs are marks inside a word, not gaps
            val inside = Character.isLetterOrDigit(cp) || when (Character.getType(cp).toByte()) {
                Character.COMBINING_SPACING_MARK, Character.NON_SPACING_MARK, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
                else -> false
            }
            if (inside && start < 0) start = i
            if (!inside && start >= 0) { out += chunk.substring(start, i); start = -1 }
            i += Character.charCount(cp)
        }
        if (start >= 0) out += chunk.substring(start)
        return out
    }

    private fun fold(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        val ascii = lower.all { it.code < 0x80 }
        val source = if (ascii) lower else Normalizer.normalize(lower, Normalizer.Form.NFKC)
        val out = StringBuilder(source.length)
        for (i in source.indices) {
            val c = source[i]
            when {
                c in 'a'..'z' || c in '0'..'9' -> out.append(c)
                c.isWhitespace() -> out.append(' ')
                c in APOSTROPHES -> Unit
                c == '&' -> out.append(" and ")
                // ke$ha, a$ap, p!nk
                c == '$' && source.getOrNull(i + 1)?.isLetter() == true -> out.append('s')
                c == '!' && source.getOrNull(i - 1)?.isLetter() == true && source.getOrNull(i + 1)?.isLetter() == true -> out.append('i')
                c.code < 0x80 -> out.append(c)
                else -> out.append(LETTERS[c] ?: bare(c))
            }
        }
        return out.toString()
    }

    // accents go where they are optional in writing; elsewhere, like か and が, a mark makes another letter
    private fun bare(c: Char): String {
        if (c.code in 0x300..0x36F || c.code in 0x591..0x5C7 || c.code in 0x64B..0x65F || c.code == 0x670 || c.code == 0x640) return ""
        // only picks how the sign before it is drawn, as in a red heart
        if (c.code in 0xFE00..0xFE0F) return ""
        if (c in '가'..'힣') return (c - '가').let { "${'\u1100' + it / 588}${VOWELS[it % 588 / 28]}${ENDINGS[it % 28]}" }
        return when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.ARABIC ->
                Normalizer.normalize(c.toString(), Normalizer.Form.NFD).take(1)
            else -> c.toString()
        }
    }

    // how well a name answers what was typed: 3 the whole name, 2 its start, 1 the start of a word in it
    fun matchScore(query: String, name: String): Int {
        val q = words(query).joinToString(" ")
        val n = words(name).joinToString(" ")
        return when {
            q.isEmpty() -> 0
            n == q -> 3
            n.startsWith(q) -> 2
            " $n".contains(" $q") -> 1
            else -> 0
        }
    }

    // letters to change, add, drop or swap to turn [typed] into [word], or with [start] into the start of it; above [limit] it stops counting
    internal fun distance(typed: String, word: String, limit: Int, start: Boolean = false): Int {
        val n = typed.length
        val m = if (start) minOf(word.length, n + limit) else word.length
        if (!start && kotlin.math.abs(n - m) > limit) return limit + 1
        var before = IntArray(m + 1)
        var last = IntArray(m + 1) { it }
        var row = IntArray(m + 1)
        for (i in 1..n) {
            row[0] = i
            var best = i
            for (j in 1..m) {
                val same = typed[i - 1] == word[j - 1]
                var cost = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (same) 0 else 1)
                if (i > 1 && j > 1 && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1]) cost = minOf(cost, before[j - 2] + 1)
                row[j] = cost
                if (cost < best) best = cost
            }
            if (best > limit) return limit + 1
            val spare = before; before = last; last = row; row = spare
        }
        return if (start) last.min() else last[m]
    }
}
