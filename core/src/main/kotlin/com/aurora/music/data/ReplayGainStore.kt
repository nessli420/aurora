package com.aurora.music.data

import com.aurora.music.playback.loudness.GainTags
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import kotlin.concurrent.thread

/** Levels found on this device. [looked] once its tags were read, [stamp] tells the version of the file it is about. */
data class RgEntry(val track: Float = 0f, val album: Float = 0f, val trackPeak: Float = 0f, val albumPeak: Float = 0f,
    val tagged: Boolean = false, val measured: Boolean = false, val failed: Boolean = false, val looked: Boolean = false, val stamp: Long = 0)

// keyed by absolute path so gains survive a mediastore rescan that renumbers ids
class ReplayGainStore(filesDir: File) {
    private val file = File(filesDir, "rg_gains.json")
    private val gson = Gson()
    private val lock = Any()

    @Volatile private var loaded: Map<String, RgEntry>? = null
    // parsed off main, reads and merges wait here so a write can't replace an unread file
    private val map: Map<String, RgEntry> get() = loaded ?: synchronized(lock) { loaded ?: load().also { loaded = it } }

    init { thread(name = "rg-gains-load", isDaemon = true) { map.size } }

    private fun load(): Map<String, RgEntry> = runCatching {
        if (!file.exists()) emptyMap()
        else gson.fromJson<Map<String, RgEntry>>(file.readText(), object : TypeToken<Map<String, RgEntry>>() {}.type) ?: emptyMap()
    }.getOrDefault(emptyMap())

    private fun persist() = runCatching { persistBackupFileAtomically(file, gson.toJson(map).toByteArray(Charsets.UTF_8)) }

    fun get(path: String): RgEntry? = map[path]

    fun gainsFor(path: String): GainTags? =
        map[path]?.let { GainTags.of(it.track, it.album, it.trackPeak, it.albumPeak) }?.takeIf { it.known }

    fun putAll(entries: Map<String, RgEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            loaded = map + entries
            persist()
        }
    }

    /** songs with a level. */
    val size: Int get() = map.values.count { it.track != 0f || it.album != 0f }

    fun clear() = synchronized(lock) { loaded = emptyMap(); persist() }
}
