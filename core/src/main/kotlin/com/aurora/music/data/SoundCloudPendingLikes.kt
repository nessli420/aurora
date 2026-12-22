package com.aurora.music.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import java.io.File

data class PendingLike(val liked: Boolean = true, val sentAt: Long = 0L)

enum class SoundCloudSyncStatus { IDLE, QUEUED, SYNCING, VERIFICATION_REQUIRED, SIGN_IN_REQUIRED }

// likes soundcloud hasn't taken yet; liked songs shows them until soundcloud's own list agrees
class SoundCloudPendingLikes(filesDir: File? = null, internal val retryDelayMs: Long = 15_000,
    private val write: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) {
    private val file = filesDir?.let { File(it, "soundcloud_pending_likes.json") }
    private val gson = Gson()
    private val lock = Any()
    private val sendLocks = HashMap<String, Mutex>()
    private val retryAt = HashMap<String, Long>()
    private val lastWrite = HashMap<String, Long>()
    private val logins = HashMap<String, String>()
    private val retries = HashMap<String, Job>()

    @Volatile private var map: Map<String, Map<String, PendingLike>> = load()
    private val restored = map.mapValues { it.value.keys.toMutableSet() }
    private val statuses = MutableStateFlow(map.filterValues { likes -> likes.values.any { it.sentAt == 0L } }
        .mapValues { SoundCloudSyncStatus.QUEUED })
    val syncStatuses = statuses.asStateFlow()

    private fun load(): Map<String, Map<String, PendingLike>> = file?.let { saved ->
        readStoreFile(saved) { gson.fromJson<Map<String, LinkedHashMap<String, PendingLike>>>(it.readText(),
            object : TypeToken<Map<String, LinkedHashMap<String, PendingLike>>>() {}.type) }
    }.orEmpty()

    private fun persist() = runCatching { file?.let { write(it, gson.toJson(map).toByteArray(Charsets.UTF_8)) } }

    fun of(user: String): Map<String, PendingLike> = map[user].orEmpty()

    fun waiting(user: String): Int = of(user).values.count { it.sentAt == 0L }

    fun set(user: String, track: String, like: PendingLike) = synchronized(lock) {
        restored[user]?.remove(track)
        edit(user) { it.remove(track); it[track] = like }
        if (user !in statuses.value) status(user, SoundCloudSyncStatus.QUEUED)
    }

    // Compare by identity: two successive taps can produce identical values with an opposite intent in between.
    internal fun settle(user: String, key: String, expected: PendingLike, accepted: PendingLike? = null) = synchronized(lock) {
        if (accepted != null) lastWrite[user] = System.nanoTime()
        if (of(user)[key] === expected) edit(user) { likes ->
            restored[user]?.remove(key)
            if (accepted == null) likes.remove(key) else likes[key] = accepted
        }
    }

    internal fun isCurrentPage(user: String, started: Long) = synchronized(lock) { lastWrite[user]?.let { started - it >= 0 } ?: true }

    internal fun observed(user: String, key: String, expected: PendingLike, matches: Boolean, now: Long, started: Long) = synchronized(lock) {
        if (!isCurrentPage(user, started)) return@synchronized
        // A cached listing can predate an in-flight toggle. Never discard a new unsent intent based on that listing.
        if ((matches && (expected.sentAt > 0 || restored[user]?.contains(key) == true)) ||
            (expected.sentAt > 0 && now - expected.sentAt > SENT_GRACE_MS)) {
            settle(user, key, expected)
            if (statuses.value[user] != SoundCloudSyncStatus.SYNCING && waiting(user) == 0) status(user, SoundCloudSyncStatus.IDLE)
        }
    }

    internal fun sendLock(user: String) = synchronized(lock) { sendLocks.getOrPut(user) { Mutex() } }

    internal fun useLogin(user: String, token: String) = synchronized(lock) {
        if (logins.put(user, token) != token) {
            retries.remove(user)?.cancel()
            if (statuses.value[user] == SoundCloudSyncStatus.SIGN_IN_REQUIRED)
                status(user, if (waiting(user) > 0) SoundCloudSyncStatus.QUEUED else SoundCloudSyncStatus.IDLE)
        }
    }

    internal fun forgetLogin(token: String) = synchronized(lock) {
        val user = logins.entries.firstOrNull { it.value == token }?.key ?: return@synchronized
        logins.remove(user)
        retries.remove(user)?.cancel()
    }

    internal fun canSend(user: String, token: String, verify: Boolean): Boolean = synchronized(lock) {
        logins[user] == token && when (statuses.value[user]) {
            SoundCloudSyncStatus.VERIFICATION_REQUIRED -> verify
            SoundCloudSyncStatus.SIGN_IN_REQUIRED -> false
            else -> System.currentTimeMillis() >= (retryAt[user] ?: 0L)
        }
    }

    internal fun status(user: String, value: SoundCloudSyncStatus, token: String? = null) = synchronized(lock) {
        if (token != null && logins[user] != token) return@synchronized
        statuses.value = if (value == SoundCloudSyncStatus.IDLE) statuses.value - user else statuses.value + (user to value)
    }

    internal fun postpone(user: String, token: String, delayMs: Long, retry: Job?) = synchronized(lock) {
        if (logins[user] != token) { retry?.cancel(); return@synchronized }
        retryAt[user] = System.currentTimeMillis() + delayMs
        status(user, SoundCloudSyncStatus.QUEUED)
        if (retry != null) {
            retries.put(user, retry)?.cancel()
            retry.invokeOnCompletion { synchronized(lock) { retries.remove(user, retry) } }
            retry.start()
        }
    }

    internal fun finish(user: String) = synchronized(lock) {
        if (statuses.value[user] == SoundCloudSyncStatus.SYNCING) {
            status(user, if (waiting(user) == 0) SoundCloudSyncStatus.IDLE else SoundCloudSyncStatus.QUEUED)
        }
    }

    private fun edit(user: String, change: (LinkedHashMap<String, PendingLike>) -> Unit) {
        val likes = LinkedHashMap(of(user)).also(change)
        map = if (likes.isEmpty()) map - user else map + (user to likes)
        persist()
    }

    companion object {
        const val SYNC_GAP_MS = 10 * 60_000L
        const val SENT_GRACE_MS = 5 * 60_000L
    }
}
