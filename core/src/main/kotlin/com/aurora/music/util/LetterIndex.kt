package com.aurora.music.util

/**
 * Where an alphabet strip goes for [letter] in a list sorted by name: the first title that starts with it, or the next one there is.
 * The first [fixed] rows stay on top in any order and are passed over.
 */
fun letterIndex(titles: List<String>, letter: Char, fixed: Int = 0): Int? {
    fun first(title: String) = title.trimStart().firstOrNull()?.uppercaseChar()
    val sorted = titles.drop(fixed)
    val found = if (letter == '#') sorted.indexOfFirst { first(it)?.isLetter() != true }
        else sorted.indexOfFirst { first(it) == letter }.takeIf { it >= 0 } ?: sorted.indexOfFirst { (first(it) ?: ' ') > letter }
    return if (found < 0) null else found + fixed
}
