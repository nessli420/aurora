package com.aurora.music.playback.network

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.aurora.music.R
import com.aurora.music.playback.LocalShuffleQueue
import com.aurora.music.playback.PlaybackRecovery
import com.aurora.music.playback.addToList
import com.aurora.music.playback.mixIntoList
import com.aurora.music.playback.network.endpoint.RendererException
import com.aurora.music.playback.queueToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.UUID
import kotlin.math.roundToInt

/** [ended]: played to its end, [failed]: the receiver gave up on it, [stopped]: stopped or replaced over there. */
data class NetworkReceiverState(
    val playing: Boolean, val positionMs: Long, val durationMs: Long,
    val ended: Boolean = false, val volume: Float? = null,
    val playWhenReady: Boolean? = null, val buffering: Boolean = false,
    val queueIds: List<String>? = null, val queueIndex: Int? = null, val repeatMode: Int? = null,
    val failed: Boolean = false, val stopped: Boolean = false,
    // the file this is about, the next one's once the receiver went on to that by itself
    val url: String? = null,
)

/** [fits] tells whether it can still be sent later on, or has to be made again. */
data class NetworkMedia(
    val url: String, val mimeType: String, val durationMs: Long, val processing: String,
    val sizeBytes: Long = 0,
    val audio: SharedAudio = SharedAudio(mimeType),
    // whether its samples are others than the song's, and the rate of those
    val changed: Boolean = false,
    val sourceRate: Int = 0,
    val fits: suspend () -> Boolean = { true },
    val release: () -> Unit,
)

data class ReceiverQueueItem(val uid: String, val item: MediaItem, val media: NetworkMedia)

/** A [NetworkOutputException] is a receiver's final answer, any other error may be gone at the next try. */
interface NetworkReceiver : Closeable {
    val name: String
    val kind: String
    val host: String
    val supportsVolume: Boolean get() = true
    val volumeSteps: Int get() = 100
    val ownsQueue: Boolean get() = false
    /** whether it is told the next song ahead of time. */
    val takesNext: Boolean get() = false
    /** what a song can be made into for it. Null: nothing is known. */
    suspend fun formats(): ReceiverFormats? = null
    /** takes note that [media] can't be played there. True when the song may go in a simpler form. */
    suspend fun refuse(media: NetworkMedia, error: Exception? = null): Boolean = false
    /** lines up what follows the song that plays, or takes that back. False: it has to be sent once this one is over. */
    suspend fun follow(item: MediaItem?, media: NetworkMedia?): Boolean = false
    suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long)
    suspend fun playing(value: Boolean)
    suspend fun seek(positionMs: Long)
    suspend fun volume(value: Float)
    suspend fun status(): NetworkReceiverState
    suspend fun stop()
    suspend fun loadQueue(items: List<ReceiverQueueItem>, index: Int, positionMs: Long, repeatMode: Int) {
        throw NetworkOutputException("Receiver queues are unavailable.")
    }
    /** Whether [append] works, which takes a newer Aurora on the other side. */
    suspend fun canAppend(): Boolean = false
    /** Hands over one more song, which joins the receiver's queue once [reorder] names it. */
    suspend fun append(item: ReceiverQueueItem) { throw NetworkOutputException("Receiver queues are unavailable.") }
    suspend fun seekTo(positionMs: Long, index: Int? = null) = seek(positionMs)
    suspend fun reorder(ids: List<String>) { throw NetworkOutputException("Receiver queues are unavailable.") }
    suspend fun repeat(mode: Int) = Unit
    override fun close() {}
}

@UnstableApi
class NetworkQueuePlayer(
    val receiver: NetworkReceiver,
    private val render: suspend (MediaItem) -> NetworkMedia,
    // true while the music needs the phone awake, which nothing else sees to since the phone itself is silent
    private val keepAwake: (Boolean) -> Unit = {},
    private val skipped: (MediaItem) -> Unit = {},
    // gets a string resource
    private val notice: (Int) -> Unit = {},
    // true while the music is to stop after this song, so the next one mustn't start by itself
    private val stopsAfterSong: () -> Boolean = { false },
    private val report: (Boolean, String, String?) -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private data class Entry(val item: MediaItem, val uid: String = UUID.randomUUID().toString())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transport = Mutex()
    private var queue = mutableListOf<Entry>()
    private var index = 0
    private var position = 0L
    private var length = 0L
    private var wanted = false
    private var ready = false
    private var loading = false
    private var ended = false
    // nothing of ours plays over there any more, so playing on means sending the song again
    private var stopped = false
    // what the next state gives as the reason for its position. AUTO_TRANSITION: the queue moved on by itself, for the
    // sleep timer and whoever counts plays
    private var jump: Int? = null
    private var repeat = Player.REPEAT_MODE_OFF
    private var gain = 1f
    private var volumeKnown = false
    private var audibleGain: Float? = null
    private var pendingVolume: Float? = null
    private var remoteBuffering = false
    private var failure: PlaybackException? = null
    private var commandFailed = false
    // after a command that got lost the receiver is asked soon what it really does
    private var unsure = false
    private val silence = ReceiverSilence()
    private val recovery = PlaybackRecovery()
    /** The queue it was given was too long and it has none, so the phone's own is still the one to go back to. */
    var queueRejected = false
        private set
    private var refusal: Job? = null
    private var loadJob: Job? = null
    private var generation = 0L
    private var controlsRevision = 0L
    // the queue (false) or also the place in it (true) changed here while the receiver was being loaded
    private var resync: Boolean? = null
    private var working = 0
    private var awake = false
    private var closed = false
    private var shuttingDown = false
    private var shutdownCompletion: CompletableDeferred<Unit>? = null
    private var releaseFuture: SettableFuture<Void>? = null
    private var media: NetworkMedia? = null
    private var mediaUid: String? = null
    private var ahead: Ahead? = null
    // a receiver with its own queue plays on without the phone. held: the files it has, by song, with their size;
    // waiting: songs that aren't in its queue yet; refused: those of them that can't be sent
    private val held = mutableMapOf<String, Long>()
    private val waiting = mutableSetOf<String>()
    private val refused = mutableSetOf<String>()
    private var appends: Boolean? = null
    private var delivery: Job? = null
    // it was paused for a song that is still on its way
    private var stalled = false
    private val absent: Boolean get() = stalled || queue.getOrNull(index)?.uid in waiting
    // the ids of its songs in the order they had before shuffle, also of those that are still to come
    private var original: List<String>? = null
    /** the file of the song that is up, once it has been sent. */
    val sent: NetworkMedia? get() = media.takeIf { ready && mediaUid == queue.getOrNull(index)?.uid }
    var processingDescription: String = "Preparing audio"
        private set
    var stopConfirmed: Boolean = true
        private set
    val shuffleRestoreIds: List<String>? get() = original

    // a paused receiver is polled slowly until a local play wakes the loop
    private val pollWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private val pollJob = scope.launch {
            while (isActive) {
                if (wanted || unsure) delay(POLL_MS)
                else if (withTimeoutOrNull(5_000) { pollWake.receive() } != null) continue
                if (!ready || loading || shuttingDown) continue
                val revision = generation
                val controls = controlsRevision
                try {
                    val state = transport.withLock { receiver.status() }
                    if (revision != generation || loading || shuttingDown) continue
                    silence.answered()
                    if (controls != controlsRevision) continue
                    val simpler = state.failed && wanted && media?.let { receiver.refuse(it) } == true
                    if (revision != generation || loading || shuttingDown) continue
                    unsure = false
                    val observedGain = state.volume?.takeIf { it.isFinite() }
                    volumeKnown = observedGain != null
                    observedGain?.let { gain = it.coerceIn(0f, 1f); if (gain > 0) audibleGain = gain }
                    if (receiver.ownsQueue) followQueue(state) else followSong(state, simpler)
                    // left without a reason, one that falls back a little near the end counts as a song that repeats
                    if (jump == null && contentPosition - position >= JUMP_MS) jump = Player.DISCONTINUITY_REASON_INTERNAL
                    invalidateState()
                    refreshAhead()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (revision != generation || loading || shuttingDown) continue
                    if (e is NetworkOutputException) fail(e.message ?: LOST)
                    else if (silence.missed(SystemClock.uptimeMillis())) fail(LOST)
                }
            }
    }

    private fun followSong(state: NetworkReceiverState, simpler: Boolean) {
        if (state.url != null && state.url != media?.url) {
            val next = ahead?.takeIf { it.file?.url == state.url }
            // it was taken back too late, and what should play now is another one
            if (next == null) { advance(); if (ended) command { receiver.stop() }; return }
            wentOn(next)
        }
        val over = state.ended || state.failed || state.stopped
        // once it has stopped, only a seek on this side changes where to go on
        if (!over || !stopped) position = state.positionMs.coerceAtLeast(0)
        length = state.durationMs.takeIf { it > 0 } ?: length
        remoteBuffering = state.buffering
        if (over && wanted && state.ended) { advance(); return }
        if (over && wanted && state.failed) { if (simpler) { releaseMedia(); load() } else songFailed(UNPLAYABLE); return }
        stopped = over
        if (over) { wanted = false; return }
        ended = false
        if (!state.buffering) state.playWhenReady?.let { wanted = it }
        if (state.playing) recovery.heard(POLL_MS)
        prepareNext()
    }

    /** the receiver started the [next] song without being asked, right behind the last one. */
    private fun wentOn(next: Ahead) {
        val file = checkNotNull(next.file)
        ahead = null
        releaseMedia()
        media = file
        mediaUid = next.entry.uid
        index = queue.indexOfFirst { it.uid == next.entry.uid }.coerceAtLeast(0)
        length = file.durationMs
        jump = Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        processingDescription = file.processing
        recovery.songChanged()
        report(false, processingDescription, null)
    }

    private fun advance() {
        val next = followingIndex(index, queue.size, repeat)
        if (next == null) { position = maxOf(position, length); ended = true; stopped = true; wanted = false; return }
        index = next
        position = 0
        jump = Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        load()
    }

    private fun songFailed(message: String) {
        val broken = queue.getOrNull(index) ?: return fail(message)
        // repeating a song that can't be played would only try it again
        val next = followingIndex(index, queue.size, if (repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else repeat)
            ?.takeIf { it != index }
        when (if (wanted) recovery.failed(otherSongNext = next != null) else PlaybackRecovery.Step.STOP) {
            PlaybackRecovery.Step.REOPEN -> load()
            PlaybackRecovery.Step.SKIP -> { skipped(broken.item); index = checkNotNull(next); position = 0; load() }
            PlaybackRecovery.Step.STOP -> fail(message)
        }
    }

    private fun followQueue(state: NetworkReceiverState) {
        if (absent) return
        val before = queue.getOrNull(index)
        if (!mirrorQueue(state)) return
        position = state.positionMs.coerceAtLeast(0)
        length = state.durationMs.takeIf { it > 0 } ?: length
        remoteBuffering = state.buffering
        ended = state.ended
        state.playWhenReady?.let { wanted = it && !ended }
        val current = queue.getOrNull(index) ?: return
        if (before != null && current.uid != before.uid) {
            jump = Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            val missed = passed(before, current)
            if (missed.isNotEmpty() && appends == false) { index = queue.indexOf(missed.first()); position = 0; load(); return }
            queue.removeAll(missed)
            index = queue.indexOf(current)
            // they arrived too late for their turn, so they come next
            queue.addAll(index + 1, missed)
            deliver()
        }
        // it reached the end of what it had, but more has been added since
        if (ended && state.playWhenReady != false) following()?.let { next ->
            index = next; position = 0; ended = false; wanted = true
            jump = Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            syncOwnedQueue(seekCurrent = true)
            sendPlaying()
        }
    }

    /** The songs between two that played one after the other over there, which were still on their way. */
    private fun passed(from: Entry, to: Entry): List<Entry> {
        val start = queue.indexOf(from)
        val end = queue.indexOf(to)
        val between = when {
            start < 0 -> emptyList()
            end > start -> queue.subList(start + 1, end)
            queue.drop(start + 1).all { it.uid in waiting } -> queue.drop(start + 1)
            else -> emptyList()
        }
        return between.filter { it.uid in waiting && it.uid !in refused }
    }

    private fun following(): Int? = ((index + 1 until queue.size) + if (repeat == Player.REPEAT_MODE_ALL) (0 until index) else IntRange.EMPTY)
        .firstOrNull { queue[it].uid !in refused }

    private fun mirrorQueue(state: NetworkReceiverState): Boolean {
        val ids = state.queueIds ?: return true
        val entries = queue.associateBy { it.uid }
        val current = ids.getOrNull(state.queueIndex ?: ids.indexOf(queue.getOrNull(index)?.uid))
        if (ids.size != ids.distinct().size || ids.any { it !in entries } || ids.isNotEmpty() && current == null) {
            fail("Receiver queue changed. Reconnect to resume.")
            return false
        }
        queue = withWaiting(ids, queue.map { it.uid }, waiting).map(entries::getValue).toMutableList()
        index = queue.indexOfFirst { it.uid == current }.coerceAtLeast(0)
        state.repeatMode?.takeIf { it in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL }?.let { repeat = it }
        return true
    }

    private fun fail(message: String) {
        delivery?.cancel()
        dropAhead()
        wanted = false
        ready = false
        loading = false
        stopped = false
        failure = PlaybackException(message, null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        report(false, processingDescription, message)
        invalidateState()
    }

    /** Work the phone stays awake for. The caller starts it once it has kept the job. */
    private fun busy(block: suspend CoroutineScope.() -> Unit): Job {
        working++
        updateAwake()
        return scope.launch(start = CoroutineStart.LAZY, block = block).also { job -> job.invokeOnCompletion { working--; updateAwake() } }
    }

    private fun updateAwake() {
        val needed = !closed && (working > 0 || wanted && ready)
        if (needed == awake) return
        awake = needed
        keepAwake(needed)
    }

    /** Weak wi-fi loses a request now and then, and a speaker refuses some while it starts, so it is made again after a moment. */
    private suspend fun <T> retried(block: suspend () -> T): T {
        val revision = generation
        val since = SystemClock.uptimeMillis()
        for (attempt in 1 until TRIES) {
            try { return block() }
            catch (e: CancellationException) { throw e }
            catch (e: NetworkOutputException) { throw e }
            // one that took this long would only take as long again
            catch (e: Exception) { if (SystemClock.uptimeMillis() - since > RETRY_WITHIN_MS) throw e }
            delay(attempt * 1_000L)
            if (revision != generation) throw CancellationException("It was about a queue that is gone.")
        }
        return block()
    }

    private suspend fun optional(block: suspend () -> Unit) =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) {}

    /** Whoever calls this tells the listeners: after a tap they have to hear that it was one. */
    private fun load() {
        if (shuttingDown || queueRejected) return
        val previous = loadJob
        previous?.cancel()
        delivery?.cancel()
        val revision = ++generation
        val entry = queue.getOrNull(index)
        ready = false
        loading = entry != null
        ended = false
        stopped = false
        stalled = false
        remoteBuffering = false
        resync = null
        failure = null
        length = 0
        if (ahead?.entry?.uid != entry?.uid) dropAhead()
        report(loading, if (loading) "Preparing audio" else "", null)
        val job = busy {
            try {
                previous?.join()
                if (entry == null) {
                    try { transport.withLock { receiver.stop(); if (receiver.ownsQueue) receiver.reorder(emptyList()) } }
                    finally { releaseMedia(); dropAhead() }
                    wanted = false; invalidateState(); return@busy
                }
                // speakers may refuse it after a song has ended, and the next one takes the last one's place anyway
                transport.withLock { if (receiver.ownsQueue) retried { receiver.stop() } else optional { receiver.stop() } }
                val sent = if (receiver.ownsQueue) sendQueue() else sendSong(entry)
                length = sent?.durationMs ?: 0
                if (sent != null) processingDescription = sent.processing
                silence.answered()
                report(false, processingDescription, null)
                invalidateState()
                val late = resync
                resync = null
                if (late != null) { if (receiver.ownsQueue) syncOwnedQueue(late) else command { receiver.seek(position) } }
                deliver()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (revision == generation) when (e) {
                    is UnplayableSongException -> { songFailed(e.message ?: UNPLAYABLE); invalidateState() }
                    is NetworkOutputException, is RendererException -> fail(e.message ?: UNPLAYABLE)
                    else -> fail(UNPLAYABLE)
                }
            }
        }
        loadJob = job
        job.start()
    }

    private suspend fun sendSong(entry: Entry): NetworkMedia {
        if (entry.uid != mediaUid) recovery.songChanged()
        while (true) {
            val file = songFile(entry)
            try {
                transport.withLock {
                    resync = null
                    retried { receiver.load(entry.item, file, position) }
                    currentCoroutineContext().ensureActive()
                    if (resync == true) { resync = null; optional { receiver.seek(position) } }
                    applyControls()
                }
                return file
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!receiver.refuse(file, e)) throw e
                currentCoroutineContext().ensureActive()
                releaseMedia()
            }
        }
    }

    /** The end of a load: what was asked for by now, also in the time this takes. From then on commands go out directly. */
    private suspend fun applyControls() {
        var playing: Boolean? = null
        while (true) {
            val volume = pendingVolume
            if (volume != null) {
                pendingVolume = null
                if (receiver.supportsVolume) optional { receiver.volume(volume) }
            } else if (!absent && playing != wanted) {
                playing = wanted
                if (wanted) retried { receiver.playing(true) } else optional { retried { receiver.playing(false) } }
            } else break
        }
        currentCoroutineContext().ensureActive()
        ready = true
        loading = false
    }

    /** The file of the last song again when it still fits, the one prepared ahead, or a new one. */
    private suspend fun songFile(entry: Entry): NetworkMedia {
        media?.takeIf { entry.uid == mediaUid && it.fits() }?.let { return it }
        releaseMedia()
        return (takeAhead(entry) ?: renderSong(entry.item)).also { media = it; mediaUid = entry.uid }
    }

    private suspend fun renderSong(item: MediaItem): NetworkMedia {
        val file = render(item)
        try { currentCoroutineContext().ensureActive() } catch (e: CancellationException) { runCatching(file.release); throw e }
        return file
    }

    // the next song is made while this one plays, or a silence as long as that takes would follow it
    private inner class Ahead(val entry: Entry) {
        var file: NetworkMedia? = null
        // the receiver may know of it, and its answer said so
        var told = false
        var lined = false
        var asking = false
        var tries = 0
        var polls = 0
        val job = scope.launch {
            try { file = renderSong(entry.item) }
            catch (e: CancellationException) { throw e }
            // when its turn comes it gets another try, and a message if that fails too
            catch (_: Exception) {}
        }
        fun drop() { job.cancel(); file?.let { runCatching(it.release) }; file = null }
    }

    private fun prepareNext() {
        checkNext()
        ahead?.let { lineUp(it); return }
        val next = nextEntry()
        if (next == null || !wanted || position < AHEAD_AFTER_MS || length - position > AHEAD_WITHIN_MS) return
        ahead = Ahead(next)
    }

    private fun nextEntry(): Entry? = followingIndex(index, queue.size, repeat)?.let(queue::getOrNull)?.takeIf { it.uid != mediaUid }

    /** after an edit the receiver mustn't go on to a song that no longer comes next. */
    private fun checkNext() { if (ahead?.entry?.uid != nextEntry()?.uid) dropAhead() }

    private fun lineUp(next: Ahead) {
        val file = next.file ?: return
        if (stopsAfterSong()) { if (next.told) takeBack(next); return }
        if (next.lined || next.asking || next.tries >= TRIES) return
        next.asking = true
        next.tries++
        val revision = generation
        busy {
            try {
                transport.withLock {
                    if (revision != generation || ahead !== next || !ready || shuttingDown) return@withLock
                    // set first, it may arrive although the answer doesn't
                    next.told = true
                    next.lined = receiver.follow(next.entry.item, file)
                    next.told = next.lined
                }
                if (next.lined && ahead === next) report(false, processingDescription, null)
            } catch (e: CancellationException) { throw e }
            // otherwise it is sent when its turn comes
            catch (e: Exception) { if (receiver.refuse(file, e) && ahead === next) { ahead = null; next.drop() } }
            finally { next.asking = false }
        }.start()
    }

    /** [drop]: its file goes too, once the receiver has let go of it. */
    private fun takeBack(old: Ahead, drop: Boolean = false) {
        old.told = false
        old.lined = false
        old.tries = 0
        val revision = generation
        busy {
            try { transport.withLock { if (revision == generation && ready && !shuttingDown) optional { receiver.follow(null, null) } } }
            finally { if (drop) old.drop() }
        }.start()
    }

    /** a song that is lined up already is made again when the processing has changed since. */
    private suspend fun refreshAhead() {
        val next = ahead?.takeIf { it.told } ?: return
        if (++next.polls % REFRESH_POLLS == 0 && next.file?.fits?.invoke() == false && ahead === next) dropAhead()
    }

    private suspend fun takeAhead(entry: Entry): NetworkMedia? {
        val started = ahead ?: return null
        if (started.entry.uid == entry.uid) {
            started.job.join()
            if (started.file?.fits?.invoke() == true) { ahead = null; return started.file }
        }
        dropAhead()
        return null
    }

    private fun dropAhead() {
        val old = ahead ?: return
        ahead = null
        if (old.told && ready && !shuttingDown) takeBack(old, drop = true) else old.drop()
    }

    /** Sends a receiver with its own queue all of it, with the songs that are added on the way. */
    private suspend fun sendQueue(): NetworkMedia? {
        // a command that was still under way may have paused the last queue since this began
        held.clear(); waiting.clear(); refused.clear(); stalled = false
        val files = mutableMapOf<String, NetworkMedia>()
        var misses = 0
        try {
            while (true) {
                val entry = queue.firstOrNull { it.uid !in files && it.uid !in refused } ?: break
                try { files[entry.uid] = renderSong(entry.item) }
                catch (e: UnplayableSongException) {
                    refused += entry.uid
                    val next = if (queue.getOrNull(index) == entry) following() else index
                    if (next == null || ++misses > MAX_MISSES) throw NetworkOutputException(e.message ?: UNPLAYABLE)
                    if (next != index) { index = next; position = 0 }
                    skipped(entry.item)
                    continue
                }
                misses = 0
                if (files.getValue(entry.uid).sizeBytes <= 0 || queue.sumOf { files[it.uid]?.sizeBytes ?: 0 } > MAX_QUEUE_BYTES)
                    throw NetworkOutputException(TOO_LARGE)
                report(true, "Preparing track ${files.size} of ${queue.size}", null)
            }
            transport.withLock {
                val sent = queue.filter { it.uid in files }
                val items = sent.map { ReceiverQueueItem(it.uid, it.item, files.getValue(it.uid)) }
                val first = sent.indexOf(queue.getOrNull(index)).coerceAtLeast(0)
                val from = position
                val mode = repeat
                resync = null
                retried { receiver.loadQueue(items, first, from, mode) }
                currentCoroutineContext().ensureActive()
                sent.forEach { held[it.uid] = files.getValue(it.uid).sizeBytes }
                waiting.clear()
                waiting += queue.map { it.uid } - held.keys
                resync?.let { seek -> resync = null; retried { arrange(seek) } }
                optional { receiver.repeat(repeat) }
                applyControls()
            }
            return files[queue.getOrNull(index)?.uid]
        } finally { files.values.forEach { runCatching(it.release) } }
    }

    /** Gives the receiver today's order of the songs it has, and the one to play when that changed on this side. */
    private suspend fun arrange(seek: Boolean) {
        val current = queue.getOrNull(index)
        if (current != null && current.uid !in held && !stalled) { receiver.playing(false); stalled = true }
        val ids = queue.map { it.uid }.filter { it in held }
        receiver.reorder(ids)
        waiting.removeAll(ids.toSet())
        // by now another one may have been chosen
        val target = ids.indexOf(queue.getOrNull(index)?.uid)
        if (target < 0) return
        if (seek || stalled) receiver.seekTo(position, target)
        if (stalled) { receiver.playing(wanted); stalled = false }
    }

    private fun syncOwnedQueue(seekCurrent: Boolean = false) {
        if (!receiver.ownsQueue) return
        controlsRevision++
        // the one to play now always gets another try
        queue.getOrNull(index)?.let { refused -= it.uid }
        if (loading && queue.isNotEmpty()) { resync = seekCurrent || resync == true; return }
        if (!ready) { load(); return }
        command(essential = true) {
            retried { arrange(seekCurrent) }
            if (queue.isEmpty()) { wanted = false; ended = false; position = 0; length = 0; invalidateState() }
        }
        deliver()
    }

    /** Sends the songs the receiver doesn't have yet while the others play, the one to play now before all others. */
    private fun deliver() {
        if (!receiver.ownsQueue || !ready || delivery?.isActive == true || awaited() == null) return
        val job = busy {
            try {
                // an older aurora only takes whole queues, and gets the longer one when an added song is up
                if (!(appends ?: retried { receiver.canAppend() }.also { appends = it })) { if (absent) { load(); invalidateState() }; return@busy }
                var misses = 0
                while (true) {
                    if (stalled && queue.getOrNull(index)?.uid in held) transport.withLock { retried { arrange(seek = true) } }
                    val entry = awaited() ?: break
                    if (entry.uid in held || append(entry)) { misses = 0; transport.withLock { retried { arrange(seek = false) } } }
                    else if (absent && queue.getOrNull(index)?.uid in refused) {
                        val next = following()
                        if (next == null || ++misses > MAX_MISSES) throw NetworkOutputException(UNPLAYABLE)
                        index = next; position = 0
                        invalidateState()
                    }
                }
            } catch (e: CancellationException) { throw e }
            // without them the rest plays on, and they get another try when the song changes
            catch (e: Exception) {
                val message = (e as? NetworkOutputException)?.message ?: NO_ANSWER
                if (absent) fail(message) else report(false, processingDescription, message)
            }
        }
        delivery = job
        job.start()
    }

    private fun awaited(): Entry? = (queue.drop(index) + queue.take(index)).firstOrNull { it.uid in waiting && it.uid !in refused }

    /** Hands one song over, or remembers that it can't be sent. */
    private suspend fun append(entry: Entry): Boolean {
        var file: NetworkMedia? = null
        try {
            file = renderSong(entry.item)
            val item = ReceiverQueueItem(entry.uid, entry.item, file)
            if (file.sizeBytes <= 0 || queue.sumOf { held[it.uid] ?: 0 } + file.sizeBytes > MAX_QUEUE_BYTES) {
                refused += entry.uid
                notice(R.string.network_queue_full)
                return false
            }
            retried { receiver.append(item) }
            held[entry.uid] = file.sizeBytes
            return true
        } catch (_: UnplayableSongException) {
            refused += entry.uid
            skipped(entry.item)
            return false
        } finally { file?.let { runCatching(it.release) } }
    }

    private fun command(essential: Boolean = false, block: suspend () -> Unit) {
        if (shuttingDown) return
        val revision = generation
        busy {
            try {
                transport.withLock { if (revision == generation && ready && !shuttingDown) block() }
                if (commandFailed && revision == generation) { commandFailed = false; report(false, processingDescription, null) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (revision != generation) return@busy
                if (essential) fail("Receiver command failed. Reconnect to resume.")
                else {
                    commandFailed = true
                    report(false, processingDescription, e.message ?: NO_ANSWER)
                    unsure = true
                    pollWake.trySend(Unit)
                }
            }
        }.start()
    }

    private fun sendPlaying() = command { if (!absent) retried { receiver.playing(wanted) } }

    /** As on the phone: a queue that comes with its [suppliedOrder] is mixed already, and the songs to [drop] leave before it goes back to that. */
    fun shuffle(target: Int, suppliedOrder: List<String>?, drop: Collection<String> = emptyList()) {
        val enable = when (target) { 1 -> true; 0 -> false; else -> original == null }
        val current = queue.getOrNull(index)
        if (drop.isNotEmpty()) {
            val leaving = drop.toHashSet()
            queue = queue.filterIndexedTo(ArrayList()) { i, entry -> i <= index || entry.item.mediaId !in leaving }
        }
        if (enable && suppliedOrder != null) original = suppliedOrder
        else if (enable && original == null) {
            original = queue.map { it.item.mediaId }
            if (current != null) queue = (listOf(current) + queue.filterIndexed { i, _ -> i != index }.shuffled()).toMutableList()
        } else if (!enable) (suppliedOrder ?: original)?.let { order ->
            val now = queue
            queue = LocalShuffleQueue.restoredOrder(now.map { it.item.mediaId }, order, index) { now[it].item.queueToken() == null }.mapTo(ArrayList(), now::get)
            original = null
        }
        index = queue.indexOf(current).coerceAtLeast(0)
        if (receiver.ownsQueue) syncOwnedQueue() else checkNext()
        invalidateState()
    }

    fun adoptShuffle(restoreIds: List<String>?) {
        if (refusing) return
        original = restoreIds
        invalidateState()
    }

    /** Takes in more songs of a list that is still loading, in the list's own order. */
    fun fill(items: List<MediaItem>, before: Boolean, listed: (MediaItem) -> Boolean) {
        val order = original ?: return addToList(items, before, listed)
        // adding them at the end cuts off or turns down what doesn't fit
        if (queue.size + items.size <= limit) mixIntoList(items, listed) else addToList(items.shuffled(), before, listed)
        val ids = items.map { it.mediaId }
        original = if (before) ids + order else order + ids
    }

    override fun getState(): State {
        updateAwake()
        val volumeSteps = availableVolumeSteps()
        val playlist = queue.mapIndexed { i, entry ->
            MediaItemData.Builder(entry.uid).setMediaItem(entry.item)
                .setDurationUs(if (i == index && length > 0) length * 1000 else C.TIME_UNSET)
                .setIsSeekable(true).build()
        }
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .apply {
                if (volumeKnown) add(Player.COMMAND_GET_VOLUME)
                if (volumeSteps > 0) addAll(Player.COMMAND_SET_VOLUME, Player.COMMAND_GET_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME, Player.COMMAND_ADJUST_DEVICE_VOLUME,
                    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
            }.build()
        return State.Builder().setAvailableCommands(commands)
            .setPlaylist(playlist).setCurrentMediaItemIndex(if (queue.isEmpty()) C.INDEX_UNSET else index)
            .setRepeatMode(repeat).setShuffleModeEnabled(original != null).setVolume(gain)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(volumeSteps).build())
            .setDeviceVolume((gain * volumeSteps).roundToInt().coerceIn(0, volumeSteps))
            .setIsDeviceMuted(volumeKnown && gain == 0f)
            .setPlayWhenReady(wanted, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(when { failure != null || queue.isEmpty() || (!ready && !loading) -> Player.STATE_IDLE
                loading || remoteBuffering || absent -> Player.STATE_BUFFERING; ended -> Player.STATE_ENDED; else -> Player.STATE_READY })
            .setPlayerError(failure).setContentPositionMs(position).setContentBufferedPositionMs { position }
            .apply { jump?.let { setPositionDiscontinuity(it, position) }; jump = null }
            .build()
    }

    // controllers show an edit before it is accepted. one that doesn't fit stays for a moment as it was asked for, what
    // else comes in that time was meant for that queue, and then all of them hear what the queue really is
    private fun refuse(): ListenableFuture<*> {
        notice(if (receiver.ownsQueue) R.string.network_queue_full else R.string.network_queue_long)
        if (queue.isEmpty()) fail(if (receiver.ownsQueue) FULL else LONG)
        val undone = SettableFuture.create<Void>()
        refusal = scope.launch { try { delay(REFUSAL_MS) } finally { undone.set(null) } }
        return undone
    }

    private val refusing: Boolean get() = refusal?.isActive == true
    private val limit: Int get() = queueLimit(receiver.ownsQueue)

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        if (receiver.ownsQueue && mediaItems.size > limit) { queueRejected = queue.isEmpty(); return refuse() }
        val start = startIndex.takeIf { it in mediaItems.indices } ?: 0
        val window = queueWindow(mediaItems.size, start, limit)
        if (mediaItems.size > limit) notice(R.string.network_queue_long)
        refusal?.cancel()
        queueRejected = false
        queue = mediaItems.slice(window).map { Entry(it) }.toMutableList()
        index = start - window.first
        position = startPositionMs.coerceAtLeast(0)
        original = null
        load()
        return Futures.immediateVoidFuture()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (refusing || mediaItems.isEmpty()) return Futures.immediateVoidFuture()
        val room = limit - queue.size
        if (room <= 0 || receiver.ownsQueue && mediaItems.size > room) return refuse()
        if (mediaItems.size > room) notice(R.string.network_queue_long)
        queueRejected = false
        val current = queue.getOrNull(this.index)
        val added = mediaItems.take(room).map { Entry(it) }
        queue.addAll(index, added)
        this.index = queue.indexOf(current).coerceAtLeast(0)
        if (current == null) load()
        else if (receiver.ownsQueue && (ready || loading)) {
            waiting += added.map { it.uid }
            deliver()
        } else if (!receiver.ownsQueue) checkNext()
        return Futures.immediateVoidFuture()
    }

    // a new order comes as a replacement too. songs that stay keep their identity, or a receiver with its own queue
    // would be sent all of them again
    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (refusing) return Futures.immediateVoidFuture()
        if (queue.size - (toIndex - fromIndex) + mediaItems.size > limit) return refuse()
        val current = queue.getOrNull(index)
        val replaced = queue.subList(fromIndex, toIndex)
        val known = replaced.groupByTo(HashMap()) { it.item }
        val entries = mediaItems.map { item -> known[item]?.removeFirstOrNull()?.copy(item = item) ?: Entry(item) }
        replaced.clear()
        queue.addAll(fromIndex, entries)
        if (receiver.ownsQueue && (ready || loading)) waiting += entries.map { it.uid } - held.keys
        keepCurrent(current, fromIndex)
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (refusing) return Futures.immediateVoidFuture()
        val current = queue.getOrNull(index)
        val moved = queue.subList(fromIndex, toIndex).toList()
        queue.subList(fromIndex, toIndex).clear()
        queue.addAll(newIndex.coerceAtMost(queue.size), moved)
        index = queue.indexOf(current).coerceAtLeast(0)
        if (receiver.ownsQueue) syncOwnedQueue() else checkNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (refusing) return Futures.immediateVoidFuture()
        val current = queue.getOrNull(index)
        queue.subList(fromIndex, toIndex).clear()
        keepCurrent(current, fromIndex)
        return Futures.immediateVoidFuture()
    }

    /** Goes on with the [current] song after an edit, or with the one that took its place. */
    private fun keepCurrent(current: Entry?, replacedAt: Int) {
        val kept = queue.indexOfFirst { it.uid == current?.uid }
        index = if (kept >= 0) kept else replacedAt.coerceAtMost((queue.size - 1).coerceAtLeast(0))
        if (kept < 0) { position = 0; length = 0; ended = false }
        if (receiver.ownsQueue) syncOwnedQueue(seekCurrent = kept < 0) else if (kept < 0) load() else checkNext()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (!refusing && !loading && !ready) load()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (queueRejected || refusing && playWhenReady) return Futures.immediateVoidFuture()
        controlsRevision++
        wanted = playWhenReady
        when {
            wanted && ended && receiver.ownsQueue && ready -> {
                position = 0; ended = false
                syncOwnedQueue(seekCurrent = true)
                sendPlaying()
            }
            wanted && ended -> { position = 0; load() }
            wanted && (stopped || !ready && !loading) -> load()
            // the end of a load looks at the wish itself
            !stopped && !loading -> sendPlaying()
        }
        if (wanted) pollWake.trySend(Unit)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (refusing || mediaItemIndex !in queue.indices) return Futures.immediateVoidFuture()
        controlsRevision++
        position = positionMs.coerceAtLeast(0)
        if (receiver.ownsQueue) {
            if (mediaItemIndex != index) length = 0
            index = mediaItemIndex
            ended = false
            if (ready || loading) syncOwnedQueue(seekCurrent = true)
        } else if (mediaItemIndex != index) { index = mediaItemIndex; load() }
        else if (ended) load()
        else if (loading) resync = true
        else if (ready && !stopped) seekSong(queue[index])
        return Futures.immediateVoidFuture()
    }

    private fun seekSong(entry: Entry) {
        val target = position
        command {
            // near its end the receiver may be at the next song by now, which isn't the one that was meant
            val gone = mediaUid != entry.uid || ahead?.told == true && receiver.status().url.let { it != null && it != media?.url }
            if (!gone) { receiver.seek(target); return@command }
            index = queue.indexOf(entry).takeIf { it >= 0 } ?: return@command
            position = target
            load()
            invalidateState()
        }
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        if (availableVolumeSteps() == 0) return Futures.immediateVoidFuture()
        controlsRevision++
        gain = volume.coerceIn(0f, 1f)
        if (gain > 0) audibleGain = gain
        val requested = gain
        if (!ready) pendingVolume = requested
        else command { if (receiver.supportsVolume) receiver.volume(requested) }
        return Futures.immediateVoidFuture()
    }

    private fun availableVolumeSteps(): Int =
        if (receiver.supportsVolume && volumeKnown) receiver.volumeSteps.coerceIn(0, 1_000) else 0

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        val steps = availableVolumeSteps()
        return if (steps == 0) Futures.immediateVoidFuture()
        else handleSetVolume(deviceVolume.coerceIn(0, steps).toFloat() / steps)
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> =
        handleSetDeviceVolume((gain * availableVolumeSteps()).roundToInt() + 1, flags)

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> =
        handleSetDeviceVolume(((gain * availableVolumeSteps()).roundToInt() - 1).coerceAtLeast(0), flags)

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        val steps = availableVolumeSteps()
        if (steps == 0 || muted == (gain == 0f)) return Futures.immediateVoidFuture()
        return handleSetVolume(if (muted) 0f else audibleGain ?: (1f / steps))
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        controlsRevision++
        repeat = repeatMode
        if (receiver.ownsQueue) command { receiver.repeat(repeat) } else checkNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        val previous = loadJob
        previous?.cancel()
        delivery?.cancel()
        dropAhead()
        generation++
        wanted = false; loading = false; ready = false; ended = false; stopped = false; stalled = false
        val job = busy {
            previous?.join()
            transport.withLock { optional { receiver.stop() } }
            releaseMedia()
        }
        loadJob = job
        job.start()
        return Futures.immediateVoidFuture()
    }

    suspend fun shutdown() = withContext(Dispatchers.Main.immediate) {
        shutdownCompletion?.let { it.await(); return@withContext }
        val completion = CompletableDeferred<Unit>()
        shutdownCompletion = completion
        shuttingDown = true
        generation++
        wanted = false; loading = false; ready = false
        val previous = listOfNotNull(loadJob, delivery, pollJob)
        previous.forEach { it.cancel() }
        dropAhead()
        working++
        updateAwake()
        withContext(NonCancellable) {
            try {
                withTimeout(10_000) {
                    previous.joinAll()
                    transport.withLock {
                        try { receiver.stop(); stopConfirmed = true }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { stopConfirmed = false }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                stopConfirmed = false
                report(false, processingDescription, "Receiver did not confirm stop.")
            } finally {
                releaseMedia()
                closed = true
                working--
                updateAwake()
                invalidateState()
                completion.complete(Unit)
            }
        }
    }

    private fun releaseMedia() { val previous = media; media = null; mediaUid = null; previous?.let { runCatching(it.release) } }

    override fun handleRelease(): ListenableFuture<*> {
        releaseFuture?.let { return it }
        val future = SettableFuture.create<Void>()
        releaseFuture = future
        scope.launch {
            try { shutdown() } finally {
                runCatching { receiver.close() }
                future.set(null)
                scope.cancel()
            }
        }
        return future
    }

    private companion object {
        const val MAX_QUEUE_BYTES = 512L * 1024 * 1024
        const val POLL_MS = 750L
        const val TRIES = 3
        const val RETRY_WITHIN_MS = 30_000L
        const val REFRESH_POLLS = 8
        // songs in a row that can't be sent before it gives up
        const val MAX_MISSES = 5
        // a song that is only skipped through starts no download of the one after it, and a very long one not hours early
        const val AHEAD_AFTER_MS = 5_000L
        const val AHEAD_WITHIN_MS = 10 * 60_000L
        const val REFUSAL_MS = 300L
        // from one second on a position that moves back needs a reason
        const val JUMP_MS = 900L
        const val LOST = "Receiver disconnected. Reconnect to resume."
        const val NO_ANSWER = "Receiver did not respond."
        const val UNPLAYABLE = "Network playback failed. Check the receiver and source format."
        const val TOO_LARGE = "Queue exceeds the 512 MB limit."
        const val FULL = "Aurora receivers support up to 100 tracks per queue."
        const val LONG = "Queue is too large."
    }
}

open class NetworkOutputException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Only this song can't be sent or played over there. */
class UnplayableSongException(message: String, cause: Throwable? = null) : NetworkOutputException(message, cause)
