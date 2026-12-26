package com.aurora.music.data

import com.aurora.music.model.Song

// field/op/value are plain strings so they stay stable across renames and safe for persisted json
// gson rule every field nullable/defaulted
data class SmartRule(
    val field: String? = "title",
    val op: String? = "contains",
    val value: String? = "",
)

data class SmartPlaylist(
    val id: String? = "",
    val name: String? = "",
    val matchAll: Boolean? = true,        // true = AND false = OR
    val rules: List<SmartRule>? = emptyList(),
    val sortBy: String? = "title",
    val descending: Boolean? = false,
    val limit: Int? = 0,                  // 0 = no limit
    val changedAt: Long? = null,          // for the copies on other devices, null as long as nobody changed it
) {
    fun sameAs(other: SmartPlaylist): Boolean = copy(changedAt = null) == other.copy(changedAt = null)
}

class SmartPlaylistEngine(
    private val playHistory: PlayHistoryStore,
    private val downloadManager: DownloadManager,
) {

    // [liked] adds the likes of sources that don't mark them on the songs they list
    fun evaluate(sp: SmartPlaylist, source: List<Song>, liked: Set<String> = emptySet()): List<Song> {
        val events = playHistory.snapshot().filter { it.qualifiesAsPlay }
        val playCounts = countPlays(events)
        val lastPlayed = HashMap<String, Long>()
        for (e in events) for (key in e.keys) lastPlayed[key] = maxOf(lastPlayed[key] ?: 0L, e.timestamp)
        val downloaded = downloadManager.downloads.value.values.flatMapTo(HashSet()) { listOf(it.id, unmergedKey(it.id, it.title, it.artist)) }
        val now = System.currentTimeMillis()

        val rules = sp.rules.orEmpty().filter { !it.field.isNullOrBlank() }
        val matchAll = sp.matchAll ?: true
        val filtered = source.filter { s ->
            when {
                rules.isEmpty() -> true
                matchAll -> rules.all { matches(it, s, playCounts, lastPlayed, downloaded, liked, now) }
                else -> rules.any { matches(it, s, playCounts, lastPlayed, downloaded, liked, now) }
            }
        }.distinctBy { it.id }

        val sorted = when (sp.sortBy ?: "title") {
            "artist" -> filtered.sortedBy { it.artist.lowercase() }
            "album" -> filtered.sortedBy { it.album.lowercase() }
            "duration" -> filtered.sortedBy { it.durationSec }
            "playCount" -> filtered.map { it to playCounts.playsOf(it) }.sortedBy { it.second }.map { it.first }
            "lastPlayed" -> filtered.map { it to (lastPlayed.of(it) ?: 0L) }.sortedBy { it.second }.map { it.first }
            "random" -> filtered.shuffled()
            else -> filtered.sortedBy { it.title.lowercase() }
        }
        val ordered = if (sp.descending == true) sorted.reversed() else sorted
        val limit = sp.limit ?: 0
        return if (limit > 0) ordered.take(limit) else ordered
    }

    private fun matches(
        r: SmartRule,
        s: Song,
        playCounts: Map<String, Int>,
        lastPlayed: Map<String, Long>,
        downloaded: Set<String>,
        liked: Set<String>,
        now: Long,
    ): Boolean = when (r.field) {
        "title", "artist", "album", "genre", "format" -> {
            val actual = when (r.field) {
                "title" -> s.title
                "artist" -> s.artist
                "album" -> s.album
                "genre" -> s.genre
                else -> s.suffix
            }
            val v = r.value.orEmpty()
            when (r.op) {
                "is" -> actual.equals(v, true)
                "isNot" -> !actual.equals(v, true)
                "startsWith" -> actual.startsWith(v, true)
                "notContains" -> !actual.contains(v, true)
                else -> actual.contains(v, true)
            }
        }
        "duration", "bitrate", "playCount", "lastPlayedDays" -> {
            val target = r.value.orEmpty().toLongOrNull()
            if (target == null) false else {
                val actual: Long? = when (r.field) {
                    "duration" -> s.durationSec.toLong()
                    "bitrate" -> s.bitrateKbps.toLong()
                    "playCount" -> playCounts.playsOf(s).toLong()
                    // never played only "more than N days ago" should match
                    else -> lastPlayed.of(s)?.let { (now - it) / DAY_MS }
                }
                when {
                    actual == null -> r.op == "gt"
                    r.op == "gt" -> actual > target
                    r.op == "lt" -> actual < target
                    else -> actual == target
                }
            }
        }
        "liked" -> (s.liked || s.id in liked) == (r.op != "isFalse")
        "downloaded" -> s.keys.any { it in downloaded } == (r.op != "isFalse")
        else -> true
    }

    private fun Map<String, Long>.of(song: Song): Long? = song.keys.mapNotNull { this[it] }.maxOrNull()

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
