package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Plays one stretch of a song on a player of its own, so it never reaches the queue, the play history or scrobbling. */
interface PreviewOutput {
    /**
     * Returns once the stretch has played, throws when it can't, and goes quiet when cancelled.
     * [startMs] takes the song's real length, and [onPlaying] the length of the stretch as it becomes audible.
     */
    suspend fun play(song: Song, startMs: suspend (durationMs: Long) -> Long, onPlaying: (lengthMs: Long) -> Unit)
}

/** The app's own player, which waits while a preview plays. */
interface PreviewedPlayer {
    val playing: Flow<Boolean>
    fun hold()
    fun release(resume: Boolean)
}

/** [startedAt] is in [System.nanoTime] and 0 while the song is still loading. */
data class PreviewState(val song: Song? = null, val startedAt: Long = 0, val lengthMs: Long = PreviewWindow.LENGTH_MS)

/** Short previews, one at a time. Runs on a single thread's [scope]. */
class SongPreviews(
    private val scope: CoroutineScope,
    private val output: PreviewOutput,
    private val player: PreviewedPlayer,
    private val lyrics: suspend (Song) -> Lyrics?,
    private val onFailed: (Song) -> Unit,
) {
    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()
    private var job: Job? = null
    private var holding = false
    private var resumeAfter = false

    // between one preview and the next the player keeps waiting, until this is false again
    var staying = false
        set(value) {
            field = value
            if (!value && job == null) giveBack(resume = true)
        }

    fun toggle(song: Song) { if (_state.value.song?.id == song.id) stop() else start(song) }

    fun play(song: Song) { if (_state.value.song?.id != song.id) start(song) }

    fun stop() = end(resume = true)

    private fun start(song: Song) {
        val before = job
        before?.cancel()
        _state.value = PreviewState(song)
        job = scope.launch {
            before?.join()
            // it can have been started by hand since the last preview
            val busy = player.playing.first()
            if (!holding || busy) {
                resumeAfter = busy
                holding = true
                player.hold()
            }
            withTimeoutOrNull(HOLD_WAIT_MS) { player.playing.first { !it } }
            // whoever presses play on the real player wants that instead
            val taken = launch { player.playing.first { it }; end(resume = false) }
            // not a child of this preview, so a slow lookup never holds it up
            val words = scope.async { try { lyrics(song) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } }
            val asked = System.nanoTime()
            try {
                output.play(song, startMs = { duration ->
                    val left = LYRICS_WAIT_MS - (System.nanoTime() - asked) / 1_000_000
                    PreviewWindow.startMs(duration, withTimeoutOrNull(left.coerceAtLeast(1)) { words.await() })
                }) { length -> _state.value = PreviewState(song, System.nanoTime(), length) }
            } catch (_: TimeoutCancellationException) {
                onFailed(song)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onFailed(song)
            } finally {
                words.cancel()
                taken.cancel()
            }
            job = null
            _state.value = PreviewState()
            if (!staying) giveBack(resume = true)
        }
    }

    private fun end(resume: Boolean) {
        val before = job ?: return
        job = null
        before.cancel()
        _state.value = PreviewState()
        scope.launch {
            before.join()
            // another preview that started meanwhile keeps the player waiting
            if (job == null && !(staying && resume)) giveBack(resume)
        }
    }

    private fun giveBack(resume: Boolean) {
        if (!holding) return
        holding = false
        player.release(resume && resumeAfter)
    }

    private companion object {
        const val HOLD_WAIT_MS = 2_000L
        const val LYRICS_WAIT_MS = 1_500L
    }
}
