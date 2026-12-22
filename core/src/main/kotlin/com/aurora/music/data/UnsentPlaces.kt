package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeout
import retrofit2.HttpException
import java.io.File

/** The last report about a book or episode that didn't get through. Nullable where gson can leave a field out. */
internal data class UnsentPlace(
    val song: SavedTrack? = null,
    val event: PlaybackReportEvent? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val listenedMs: Long = 0,
    val startedAtMs: Long = 0,
    val heardAtMs: Long = 0,
)

/**
 * Where books and episodes were left while their server couldn't be told, being offline or away from the network it is on.
 * It hears of it once it answers again.
 */
class UnsentPlaces(dir: File, private val persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) {
    private val file = File(dir, "unsent_places.json")
    private val gson = Gson()
    private val lock = Any()
    private val places = load()
    private val waiting = MutableStateFlow(places.isNotEmpty())

    private fun load(): LinkedHashMap<String, UnsentPlace> = runCatching {
        if (!file.exists()) LinkedHashMap()
        else gson.fromJson<Map<String, UnsentPlace?>>(file.readText(), object : TypeToken<Map<String, UnsentPlace?>>() {}.type)
            .orEmpty().mapNotNull { (id, place) -> place?.takeIf { it.song?.spokenPart != null && it.event != null }?.let { id to it } }.toMap(LinkedHashMap())
    }.getOrDefault(LinkedHashMap())

    /** Sends the reports about [song] to [server] and keeps the last one it wasn't told. */
    fun keeping(server: PlaybackReportTarget, song: Song, offline: () -> Boolean) = PlaybackReportTarget(server.song) { report ->
        if (offline()) keep(song, report)
        else {
            // also when it takes too long and is cancelled
            try { server.send(report) } catch (e: Throwable) { keep(song, report); throw e }
            if (report.savesPlace) told(song, report)
        }
    }

    private fun keep(song: Song, report: PlaybackReport) {
        val part = song.spokenPart ?: return
        if (!report.savesPlace) return
        // only what finds its account and its place again
        val track = Song(song.id, "", "", "", "", 0, playbackSource = song.playbackSource, spokenPart = part.copy(chapters = emptyList())).toSavedTrack()
        val place = UnsentPlace(track, report.event, report.positionMs, report.durationMs, report.listenedMs, report.startedAtMs,
            report.heardAtMs ?: System.currentTimeMillis())
        change(part.itemId, place.heardAtMs) {
            places[part.itemId] = place
            while (places.size > MAX_PLACES) places.remove(places.keys.first())
        }
    }

    private fun told(song: Song, report: PlaybackReport) {
        val id = song.spokenPart?.itemId ?: return
        if (synchronized(lock) { id in places }) change(id, report.heardAtMs ?: Long.MAX_VALUE)
    }

    // unless it was heard on since [heardAtMs]
    private fun change(id: String, heardAtMs: Long, keep: () -> Unit = {}) {
        synchronized(lock) {
            if ((places[id]?.heardAtMs ?: 0) > heardAtMs) return
            places.remove(id)
            keep()
            waiting.value = places.isNotEmpty()
            runCatching { if (places.isEmpty()) file.delete() else persist(file, gson.toJson(places).toByteArray(Charsets.UTF_8)) }
        }
    }

    /** Tells the servers what they missed while [online], again and again until all have answered. What belongs to another account waits for that one. */
    suspend fun deliver(online: Flow<Boolean>, targetFor: (Song) -> PlaybackReportTarget?) =
        combine(online, waiting) { up, any -> up && any }.distinctUntilChanged().collectLatest {
            while (it) { deliver(targetFor); delay(RETRY_MS) }
        }

    private suspend fun deliver(targetFor: (Song) -> PlaybackReportTarget?) {
        for (id in synchronized(lock) { places.keys.toList() }) {
            val place = synchronized(lock) { places[id] } ?: continue
            val target = place.song?.toSong()?.let(targetFor) ?: continue
            val report = PlaybackReport(target.song, "unsent-$id", place.event ?: continue, PlaybackReportState.STOPPED, place.positionMs,
                place.durationMs, place.listenedMs, place.startedAtMs, heardAtMs = place.heardAtMs)
            try { withTimeout(SEND_MS) { target.send(report) } } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // no longer on the server
                if ((e as? HttpException)?.code() == 404) change(id, place.heardAtMs)
            }
        }
    }

    private companion object {
        const val MAX_PLACES = 200
        const val SEND_MS = 8_000L
        const val RETRY_MS = 10 * 60_000L
    }
}
