package com.aurora.music.data

import java.util.Locale

// "hd600", "HD 600" and "hd-600" all find the same model
object HeadphoneSearch {
    const val LEAST = 2

    fun matches(name: String, query: String): Boolean {
        val within = joined(name)
        return query.split(' ').map(::joined).filter { it.isNotEmpty() }.let { terms -> terms.isNotEmpty() && terms.all { it in within } }
    }

    fun ranked(found: List<EqProfile>, query: String): List<EqProfile> = tiers(found, query).flatten()

    // library before web among equal matches; [append] keeps shown rows in place
    fun merge(library: List<EqProfile>, web: List<EqProfile>, query: String, append: Boolean = false): List<EqProfile> {
        val own = tiers(library, query)
        val other = tiers(web, query)
        return (if (append) own.flatten() + other.flatten() else own.indices.flatMap { own[it] + other[it] }).distinctBy { it.id }
    }

    // whole words first, then the start of words, then anything
    private fun tiers(found: List<EqProfile>, query: String): List<List<EqProfile>> {
        val asked = words(query)
        val whole = asked.joinToString("")
        val scored = found.map { it to words(it.name) }
            .sortedWith(compareByDescending<Pair<EqProfile, List<String>>> { it.first.name.startsWith(query.trim(), ignoreCase = true) }.thenBy { it.second.size }.thenBy { it.first.name.length })
            .groupBy { (_, name) -> tier(name, asked, whole) }
        return List(3) { scored[it].orEmpty().map { (profile, _) -> profile } }
    }

    private fun tier(name: List<String>, asked: List<String>, whole: String): Int {
        val starts = name.indices.map { name.drop(it).joinToString("") }
        return when {
            asked.all { it in name } || name.indices.any { from -> (from until name.size).any { to -> name.subList(from, to + 1).joinToString("") == whole } } -> 0
            asked.all { word -> name.any { it.startsWith(word) } } || starts.any { it.startsWith(whole) } -> 1
            else -> 2
        }
    }

    private fun joined(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun words(text: String) = text.lowercase(Locale.ROOT).map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }
}
