package com.aurora.music.data

import com.aurora.music.playback.lossless.LosslessFormats

data class LocalRescanResult(val added: Int, val removed: Int, val total: Int) {
    val changed: Boolean get() = added > 0 || removed > 0
}

object LocalRescan {
    // android has no reader for these, so their tags are read here
    val OWN_TAGS = LosslessFormats.EXTENSIONS + setOf("dsf", "dff")
    val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "alac", "mka") + OWN_TAGS
    // android calls these music, but nothing here can play them
    val UNPLAYABLE = setOf("wma", "asf", "tak", "mpc", "mp+", "mpp", "ofr", "ofs", "shn")

    fun plays(name: String, mime: String): Boolean {
        val suffix = name.substringAfterLast('.', "").lowercase()
        return suffix in AUDIO_EXTENSIONS || mime.startsWith("audio/") && suffix !in UNPLAYABLE
    }

    fun result(before: Set<String>, after: Set<String>) =
        LocalRescanResult(added = (after - before).size, removed = (before - after).size, total = after.size)

    // the deepest matching rule wins; kept folders beat an excluded parent but not an exclusion of themselves
    fun inScope(path: String, folders: Collection<String>, excluded: Collection<String>, kept: Collection<String> = emptyList()): Boolean {
        if (folders.isEmpty() && excluded.isEmpty()) return true
        fun depth(roots: Collection<String>) = roots.map { it.trimEnd('/') }
            .filter { it.isNotBlank() && (path.equals(it, true) || path.startsWith("$it/", true)) }.maxOfOrNull { it.length } ?: -1
        val include = maxOf(depth(folders + kept), if (folders.isEmpty()) 0 else -1)
        return include >= 0 && include > depth(excluded)
    }

    fun roots(paths: Collection<String>): List<String> {
        val kept = ArrayList<String>()
        paths.map { it.trimEnd('/') }.filter { it.isNotBlank() }.distinct().sortedBy { it.length }.forEach { path ->
            if (kept.none { path == it || path.startsWith("$it/") }) kept += path
        }
        return kept
    }
}
