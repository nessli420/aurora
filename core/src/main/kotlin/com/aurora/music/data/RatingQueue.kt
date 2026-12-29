package com.aurora.music.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// ratings a service doesn't have yet, kept on disk until it does; only the newest one for a song or album counts
class RatingQueue(
    private val scope: CoroutineScope,
    private val file: File?,
    private val retryDelaysMs: List<Long> = listOf(15_000, 30_000, 60_000, 120_000, 300_000),
    // false while there is no account to send to
    private val ready: () -> Boolean = { true },
    // how many fit in one request
    private val batch: Int,
    private val persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically,
    // by mbid, for one that must not be sent yet
    private val held: (String) -> Boolean = { false },
    private val send: suspend (List<PendingRating>) -> SubmitResult,
) {
    // a rating as gson reads it, where anything can be missing
    private class Read(val kind: RatingKind? = null, val mbid: String? = null, val value: Int? = null) {
        fun rating() = if (kind == null || mbid.isNullOrBlank() || value == null) null else PendingRating(kind, mbid, value)
    }

    private val gson = Gson()
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val login = AtomicInteger()
    private val _pending = MutableStateFlow(file?.let(::load).orEmpty())
    private val writer = file?.let { StoreWriter(it, ::save) { gson.toJson(_pending.value.values.toList()).toByteArray(Charsets.UTF_8) } }
    private val _loginRefused = MutableStateFlow(false)

    // by mbid
    val pending: StateFlow<Map<String, PendingRating>> = _pending.asStateFlow()
    // the service takes nothing from this login any more, so everything waits for a new one
    val loginRefused: StateFlow<Boolean> = _loginRefused.asStateFlow()
    val size: Int get() = _pending.value.size

    fun waiting(mbid: String): PendingRating? = _pending.value[mbid]

    fun put(item: PendingRating) {
        synchronized(lock) { change(_pending.value + (item.mbid to item)) }
        flush()
    }

    // what waits for [from] goes to [to], unless that has a rating of its own waiting
    fun move(from: String, to: String) {
        synchronized(lock) { waiting(from)?.let { change(_pending.value - from + (to to (waiting(to) ?: it.copy(mbid = to)))) } }
        flush()
    }

    fun drop(mbid: String) = synchronized(lock) { change(_pending.value - mbid) }

    // for signing out
    fun clear() = synchronized(lock) { forgetLogin(); change(emptyMap()); file?.let(::unreadableCopies).orEmpty().forEach { it.delete() } }

    // the account signed in, so what was refused before may work now
    fun loginChanged() {
        synchronized(lock) { forgetLogin() }
        flush()
    }

    // starts a drain or ends the pause of the running one, safe to call whenever the account or the connection might have changed
    fun flush() {
        if (!running.compareAndSet(false, true)) { wake.trySend(Unit); return }
        scope.launch {
            val refused = try { drain() } finally { running.set(false) }
            // a rating added while the last check ran would otherwise wait for the next one
            if (refused != login.get() && ready() && sendable().isNotEmpty()) flush()
        }
    }

    // for an app that is about to close
    fun flushNow(): Boolean = writer?.flushNow() ?: true

    private fun sendable() = _pending.value.values.filterNot { held(it.mbid) }

    // returns the login that was refused, null when nothing is left to send
    private suspend fun drain(): Int? {
        var failures = 0
        var most = batch
        while (ready()) {
            // whatever this was about is part of the next request
            wake.tryReceive()
            val (current, next) = synchronized(lock) { login.get() to sendable().take(most) }
            if (next.isEmpty()) return null
            // on disk before it is sent, or closing the app now could lose it
            flushNow()
            val result = try { send(next) } catch (_: IOException) { SubmitResult.RETRY }
            if (result == SubmitResult.RETRY) {
                val woken = withTimeoutOrNull(retryDelaysMs[minOf(failures++, retryDelaysMs.lastIndex)]) { wake.receive() }
                if (woken != null) failures = 0
                continue
            }
            failures = 0
            synchronized(lock) {
                when {
                    // the answer was for a login that is gone, so they are sent again with the new one
                    current != login.get() -> Unit
                    result == SubmitResult.UNAUTHORIZED -> { _loginRefused.value = true; return current }
                    // smaller requests until the bad one is alone
                    result == SubmitResult.REJECTED && next.size > 1 -> most = next.size / 2
                    else -> {
                        if (result == SubmitResult.SENT) _loginRefused.value = false else most = batch
                        // one that was replaced on the way still has to go
                        change(_pending.value - next.filter { it == waiting(it.mbid) }.map { it.mbid }.toSet())
                    }
                }
            }
        }
        return null
    }

    // callers hold the lock
    private fun forgetLogin() { login.incrementAndGet(); _loginRefused.value = false }

    // callers hold the lock
    private fun change(next: Map<String, PendingRating>) {
        if (next == _pending.value) return
        _pending.value = next
        writer?.changed()
    }

    // a full disk still lets go of a file, and an old one would send its ratings again at the next start
    private fun save(file: File, bytes: ByteArray) {
        try { persist(file, bytes) } catch (full: IOException) { if (size > 0) throw full else Files.deleteIfExists(file.toPath()) }
    }

    private fun load(file: File): Map<String, PendingRating>? = readStoreFile(file) {
        gson.fromJson<List<Read?>>(it.readText(), object : TypeToken<List<Read?>>() {}.type)?.mapNotNull { it?.rating() }?.associateBy { it.mbid }
    }
}
