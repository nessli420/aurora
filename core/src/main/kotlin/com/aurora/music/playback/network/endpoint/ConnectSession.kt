package com.aurora.music.playback.network.endpoint

import com.aurora.music.data.stripMergeNamespace
import com.aurora.music.model.Song
import com.aurora.music.playback.network.endpoint.RendererJson.MAX_POSITION_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class ConnectSession(
    val peer: PairedRenderer,
    private val scope: CoroutineScope,
    private val lostAfterMs: Long = 15_000,
) : AutoCloseable {
    private val clients = (listOf(peer.address) + peer.addresses).distinct().map { RendererClient(peer.copy(address = it)) }
    @Volatile private var client = clients.first()
    private val mutableStatus = MutableStateFlow<ConnectStatus?>(null)
    private val mutableError = MutableStateFlow<String?>(null)
    private val mutableConnected = MutableStateFlow(false)
    private val mutableLost = MutableStateFlow(false)
    val status: StateFlow<ConnectStatus?> = mutableStatus.asStateFlow()
    val error: StateFlow<String?> = mutableError.asStateFlow()
    val connected: StateFlow<Boolean> = mutableConnected.asStateFlow()
    val lost: StateFlow<Boolean> = mutableLost.asStateFlow()
    @Volatile var errorCode: String? = null
        private set
    val name: String get() = mutableStatus.value?.name?.ifBlank { null } ?: peer.name
    // once the connection is lost nobody knows whether the music still runs over there, so it must not start here as well
    val resumesHere: Boolean get() = mutableStatus.value?.playing == true && !mutableLost.value
    @Volatile private var receivedAt = 0L
    @Volatile private var tag: String? = null
    @Volatile private var commands = 0L
    private val sending = Mutex()
    private val adding = Mutex()
    // counts the new queues asked for, because songs still being added were meant for the one before
    @Volatile private var queues = 0
    // this device has been given a queue
    @Volatile private var filled = false
    // the device the music is still on, until this one has it
    @Volatile private var origin: ConnectSession? = null
    private val job: Job = scope.launch { poll() }

    // the clock only runs while the other device is answering
    fun positionMs(): Long {
        val current = mutableStatus.value ?: return 0
        val elapsed = if (current.playing && mutableConnected.value) ((System.nanoTime() - receivedAt) / 1_000_000 * current.speed).toLong() else 0L
        val position = current.positionMs + elapsed
        return if (current.durationMs > 0) position.coerceAtMost(current.durationMs) else position
    }

    private suspend fun poll() {
        var failures = 0
        var failingSince = 0L
        while (true) {
            val before = commands
            try {
                val (status, next) = client.connectStatus(tag, positionMs())
                // a command answered while this poll was out carries newer state, so ask again instead
                if (before == commands) apply(status, next) else tag = null
                failures = 0
                failingSince = 0L
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failures++
                tag = null
                mutableConnected.value = false
                if (failingSince == 0L) failingSince = System.currentTimeMillis()
                val code = (e as? RendererException)?.code
                val fatal = code in FATAL
                if (!fatal && clients.size > 1) client = clients[(clients.indexOf(client) + 1) % clients.size]
                if (fatal || failures >= clients.size) fail(e, "Lost the connection.")
                if (fatal || System.currentTimeMillis() - failingSince >= lostAfterMs) {
                    mutableLost.value = true
                    return
                }
                delay((failures * 1_000L).coerceAtMost(5_000))
            }
        }
    }

    // goes on when the player that asked for it is gone, so its answer still counts when the music moves to another device
    suspend fun send(command: ConnectCommand): Boolean = scope.async(start = CoroutineStart.UNDISPATCHED) {
        if (command is ConnectCommand.Play || command is ConnectCommand.Clear) queues++
        if (command is ConnectCommand.Add) add(command) else sending.withLock { sendLocked(command) }
    }.await()

    // a device refuses more than a page at once and needs seconds to find its songs, so pause and the like get through between two pages;
    // with a place in the queue the last page goes first, because the next one lands before it
    private suspend fun add(command: ConnectCommand.Add): Boolean {
        val queue = queues
        val next = mutableStatus.value?.let { command.index == it.index + 1 } == true
        return adding.withLock {
            val pages = ArrayDeque(command.tracks.chunked(CONNECT_MAX_TRACKS))
            var append = command.index < 0
            var added = false
            while (pages.isNotEmpty()) sending.withLock {
                val there = mutableStatus.value
                val idle = there?.queue?.isEmpty() == true
                // stopped over there meanwhile, and another page would start the music again
                if (queue != queues || added && idle) return added
                // an idle device starts with the first page it gets, so there the others follow it
                if (idle) append = true
                // what comes next stays next when the song over there changes meanwhile
                val index = if (append) -1 else there?.takeIf { next }?.let { it.index + 1 } ?: command.index
                if (sendLocked(ConnectCommand.Add(if (append) pages.removeFirst() else pages.removeLast(), index))) added = true
                else if (errorCode != "not_available") return false
            }
            // songs missing over there are only worth a word when none of them could be added
            if (added) { errorCode = null; mutableError.value = null }
            added
        }
    }

    private suspend fun sendLocked(command: ConnectCommand): Boolean = try {
        val (status, next) = client.connectCommand(command)
        commands++
        if (command is ConnectCommand.Play) filled = true
        apply(status, next)
        true
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { fail(e, "The command didn't reach the device."); false }

    // move hands the queue over, pause only when the other device has nothing of its own queued;
    // coming straight from another device, the queue to move is the one over there
    suspend fun handOff(behaviour: Int, play: ConnectCommand.Play?, from: ConnectSession? = null): Boolean {
        origin = from?.leave()
        try {
            val source = origin?.takeIf { behaviour == ConnectSwitch.MOVE }
            // picked again before the music had left it
            if (source?.peer?.id == peer.id) return true
            if (behaviour == ConnectSwitch.KEEP || (source == null && play == null)) return true
            val remote = withTimeoutOrNull(lostAfterMs) { status.filterNotNull().first() } ?: return true
            if (behaviour == ConnectSwitch.PAUSE && remote.queue.isNotEmpty()) return true
            // read this late, because that device plays on until this one has the queue; under the lock, so leaving again waits for it
            sending.withLock {
                // an album picked while the device was still connecting stays
                if (!filled && !sendLocked(source?.takeover() ?: play ?: return true)) return false
            }
            source?.send(ConnectCommand.Playing(false))
            return true
        } finally {
            origin?.close()
            origin = null
        }
    }

    // a device left before it answered gets nothing any more, so the music is still where it was to come from
    private fun leave(): ConnectSession? {
        if (mutableStatus.value != null) return this
        close()
        return origin.also { origin = null }
    }

    private suspend fun takeover(): ConnectCommand.Play? {
        // songs picked over there a moment ago come along
        withTimeoutOrNull(lostAfterMs) { sending.withLock { } }
        return mutableStatus.value?.takeIf { it.current != null }?.let {
            ConnectCommand.Play(it.queue, it.index - it.offset, positionMs().coerceIn(0, MAX_POSITION_MS), it.playing)
        }
    }

    fun post(command: ConnectCommand) { scope.launch { send(command) } }

    /**
     * Send the original order so the receiver can restore it when shuffle is turned off. It takes a limited number of songs at once, so the
     * others follow while it plays, and then those of [rest], the pages of a list that has not been loaded to its end.
     */
    fun playCollection(songs: List<Song>, pickedIndex: Int?, shuffle: Boolean, positionMs: Long = 0, rest: Flow<List<Song>>? = null) {
        if (songs.isEmpty()) return
        val start = pickedIndex?.coerceIn(songs.indices) ?: if (shuffle) songs.indices.random() else 0
        val from = (start - 100).coerceIn(0, (songs.size - 500).coerceAtLeast(0))
        val window = songs.subList(from, minOf(songs.size, from + 500))
        val command = ConnectCommand.Play(window.map(ConnectTrack::of), start - from, positionMs, true, anyStart = pickedIndex == null)
        val queue = ++queues
        scope.launch {
            var mixesAgain = false
            val plays = sending.withLock {
                sendLocked(command).also {
                    // the desktop app up to 4.1.0 can't mix twice, so it does that once every song is there
                    mixesAgain = status.value?.let { now -> now.shuffleTurnsOff || now.platform == "android" } == true
                    // the others can take minutes to follow, so all devices else mix from the first song on
                    if (it && shuffle && mixesAgain) sendLocked(ConnectCommand.Shuffle(true))
                }
            }
            if (!plays) return@launch
            // a merged library over there names the source of each song, a single one doesn't, and its own copy of a file has an id of its own
            val ours = HashSet<String>()
            fun names(track: ConnectTrack) = listOfNotNull(stripMergeNamespace(track.id), "${track.artist}\n${track.title}".lowercase().takeIf { track.artist.isNotBlank() })
            fun take(songs: List<Song>) = songs.forEach { ours += names(ConnectTrack.of(it)) }
            take(window)
            fun ConnectStatus?.playsOurs() = this?.current?.let { names(it).any(ours::contains) } == true
            // the answer may still show what played before
            withTimeoutOrNull(lostAfterMs) { status.first { it.playsOurs() } } ?: return@launch
            var reached = true
            var added = false
            // something else may play by now, picked here or over there
            fun stillPlays() = queue == queues && mutableStatus.value.playsOurs()
            suspend fun follow(more: List<Song>) {
                for (page in more.chunked(500)) {
                    if (!reached || !stillPlays()) return
                    take(page)
                    val taken = send(ConnectCommand.Add(page.map(ConnectTrack::of), -1))
                    added = added || taken
                    // a page whose songs are all missing over there is skipped
                    reached = taken || errorCode == "not_available"
                }
            }
            follow(songs.subList(from + window.size, songs.size))
            rest?.takeWhile { reached && stillPlays() }?.collect { follow(it) }
            // the ones before the first can only go to the end, where shuffle takes them from
            if (shuffle) follow(songs.subList(0, from))
            if (shuffle && !mixesAgain && stillPlays()) send(ConnectCommand.Shuffle(true))
            // and mixed again with the late ones, unless shuffle was turned off meanwhile
            if (shuffle && mixesAgain && added && withTimeoutOrNull(lostAfterMs) { status.first { it?.shuffle == true } } != null && stillPlays())
                sending.withLock { if (sendLocked(ConnectCommand.Shuffle(false))) sendLocked(ConnectCommand.Shuffle(true)) }
        }
    }

    fun artwork(id: String): ByteArray? = client.artwork(id)

    fun clearError() { mutableError.value = null }

    private fun fail(e: Exception, fallback: String) {
        errorCode = (e as? RendererException)?.code ?: "renderer_unreachable"
        mutableError.value = e.message ?: fallback
    }

    private fun apply(status: ConnectStatus, next: String) {
        receivedAt = System.nanoTime()
        tag = next
        errorCode = null
        mutableError.value = null
        mutableStatus.value = status
        mutableConnected.value = true
    }

    override fun close() {
        job.cancel()
        clients.forEach { it.close() }
    }

    private companion object {
        val FATAL = setOf("unauthorized", "connect_disabled", "certificate_mismatch", "unsupported_version")
    }
}
