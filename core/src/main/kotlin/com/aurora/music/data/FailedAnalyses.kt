package com.aurora.music.data

import com.aurora.music.data.remote.AuroraHttp
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Request
import java.io.File

/** The source of a song is there but holds no audio to analyse, which another try will not change. */
class UnusableAudio(message: String) : Exception(message)

/** Songs that could not be analysed. A scan that starts by itself leaves them alone for two weeks instead of loading them every time. */
class FailedAnalyses(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val gson = Gson()

    @Synchronized fun recent(): Set<String> = read().keys

    @Synchronized fun add(id: String) {
        runCatching { persistBackupFileAtomically(file, gson.toJson(read() + (id to now())).toByteArray()) }
    }

    private fun read(): Map<String, Long> = runCatching {
        gson.fromJson<Map<String, Long>>(file.readText(), object : TypeToken<Map<String, Long>>() {}.type).filterValues { now() - it in 0 until WAIT_MS }
    }.getOrDefault(emptyMap())

    private companion object { const val WAIT_MS = 14 * 24 * 3_600_000L }
}

/** Whether an address gives something right now, to tell audio that cannot be read from a lost connection. */
fun streamAnswers(url: String, headers: Map<String, String> = emptyMap()): Boolean = runCatching {
    val request = Request.Builder().url(url).header("Range", "bytes=0-1").apply { headers.forEach { (name, value) -> header(name, value) } }.build()
    AuroraHttp.base.newCall(request).execute().use { it.isSuccessful }
}.getOrDefault(false)
