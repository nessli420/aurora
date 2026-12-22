package com.aurora.music.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// what a scrobble service said to a submit: retry only when the failure was the network or a busy server,
// rejected is about the listen and unauthorized about the login
enum class SubmitResult { SENT, RETRY, REJECTED, UNAUTHORIZED }

data class PendingScrobble(val artist: String, val title: String, val album: String?, val startedAtSec: Long)

// listens that could not be delivered, kept on disk so they survive a restart and are sent once the service is reachable again
class ScrobbleQueue(
    private val scope: CoroutineScope,
    private val file: File?,
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
    private val retryDelaysMs: List<Long> = listOf(15_000, 30_000, 60_000, 120_000, 300_000),
    // false while there is no account to send to, the listens wait instead of being lost
    private val ready: () -> Boolean = { true },
    private val send: suspend (PendingScrobble) -> SubmitResult,
) {
    private val gson = Gson()
    private val items = ArrayDeque<PendingScrobble>()
    private val running = AtomicBoolean(false)
    private val login = AtomicInteger()
    private val _loginRefused = MutableStateFlow(false)
    // the service takes nothing from this login any more, so everything waits for a new one
    val loginRefused: StateFlow<Boolean> = _loginRefused.asStateFlow()

    init {
        runCatching {
            if (file != null && file.isFile) {
                val type = object : TypeToken<List<PendingScrobble?>>() {}.type
                gson.fromJson<List<PendingScrobble?>>(file.readText(), type)
                    ?.filterNotNull()?.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
                    ?.let { items.addAll(it) }
            }
        }
    }

    val size: Int get() = synchronized(items) { items.size }

    fun add(item: PendingScrobble) {
        synchronized(items) {
            items.addLast(item)
            while (items.size > MAX_ITEMS) items.removeFirst()
            save()
        }
        flush()
    }

    fun clear() = synchronized(items) { items.clear(); save() }

    // the account signed in, so what was refused before may work now
    fun loginChanged() {
        synchronized(items) { login.incrementAndGet(); _loginRefused.value = false }
        flush()
    }

    // starts a drain when none runs, safe to call whenever the account or the connection might have changed
    fun flush() {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            val refused = try { drain() } finally { running.set(false) }
            // a listen added while the last check ran would otherwise wait for the next one
            if (refused != login.get() && ready() && size > 0) flush()
        }
    }

    // returns the login that was refused, null when nothing is left to send
    private suspend fun drain(): Int? {
        var failures = 0
        var odd: PendingScrobble? = null
        while (ready()) {
            val current = login.get()
            val next = synchronized(items) { items.firstOrNull() } ?: return null
            // last.fm and listenbrainz refuse listens this old
            val result = if (nowSec() - next.startedAtSec > MAX_AGE_SEC) SubmitResult.REJECTED else send(next)
            when {
                result == SubmitResult.RETRY -> {
                    delay(retryDelaysMs[minOf(failures, retryDelaysMs.lastIndex)])
                    failures++
                }
                // it can also be something about this listen, which shows when the one after it gets through
                result == SubmitResult.UNAUTHORIZED && next != odd -> {
                    val other = synchronized(items) { items.getOrNull(1) }?.takeIf { send(it) == SubmitResult.SENT }
                    synchronized(items) {
                        if (other == null && current == login.get()) { _loginRefused.value = true; return current }
                        if (other != null) { odd = next; _loginRefused.value = false; items.remove(other); save() }
                    }
                }
                else -> {
                    failures = 0
                    synchronized(items) {
                        if (result == SubmitResult.SENT) _loginRefused.value = false
                        if (items.firstOrNull() == next) items.removeFirst()
                        save()
                    }
                }
            }
        }
        return null
    }

    // callers hold the items monitor
    private fun save() {
        val f = file ?: return
        runCatching {
            if (items.isEmpty()) f.delete() else {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(gson.toJson(items.toList()))
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
    }

    private companion object {
        const val MAX_ITEMS = 2000
        const val MAX_AGE_SEC = 14L * 24 * 3600
    }
}
