package com.aurora.music.desktop.player

import com.aurora.music.data.isRadio
import com.aurora.music.data.SpokenSeek
import com.aurora.music.R
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.DroppedSongs
import com.aurora.music.data.PlaybackCollectionIdentity
import com.aurora.music.data.SignalPath
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.platform.DesktopSettings
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.viewmodel.SongQueue
import com.aurora.music.viewmodel.Starts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

enum class RepeatMode { OFF, ALL, ONE }

val EMPTY_SONG = Song("", appString(R.string.text_nothing_playing_13ae37), "", "", "", 0)

private val IdleSignalPath: StateFlow<SignalPath> = MutableStateFlow(SignalPath())
private val NoQueueUndo: StateFlow<Long?> = MutableStateFlow(null)
private val NoLoudnessWatch = LoudnessWatch()
private val NoProofWatch = LoudnessWatch()

// what the mini player names: a station shows the song it announces, then its artist and the station's name
val PlayerUiState.shown: Song get() = radioNowPlaying?.takeIf { current.isRadio() }?.let { now ->
    current.copy(title = now.title, artist = listOf(now.artist, current.title).filter { it.isNotBlank() }.joinToString(" · "))
} ?: current

data class PlayerUiState(
    val current: Song = EMPTY_SONG,
    // the song a playing station announces in its stream, shown over the station's name
    val radioNowPlaying: com.aurora.music.data.RadioNowPlaying? = null,
    val queue: List<Song> = emptyList(),
    val isPlaying: Boolean = false,
    val positionSec: Float = 0f,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val expanded: Boolean = false,
    val speed: Float = 1.0f,
    val keepPitch: Boolean = true,
    // in semitones, and only heard while the pitch doesn't follow the speed
    val pitch: Int = 0,
    val likedIds: Set<String> = emptySet(),
    val currentIndex: Int = 0,
    val sleepTimerMinutes: Int = 0,
    val sleepEndOfTrack: Boolean = false,
    val bpm: Int = 0,
    val camelot: String = "",
    val keyName: String = "",
    val isMix: Boolean = false,
    val timelineDurationSec: Int = 0,
    val isLive: Boolean = false,
    val hasVideo: Boolean = false,
    val videoLoading: Boolean = false,
    val videoQualityHeight: Int? = null,
    val videoIsCanvas: Boolean = false,
    val supportsCanvas: Boolean = false,
    val supportsMusicVideo: Boolean = false,
    val longFormSkipButtons: Boolean = true,
    // where autoplay's picks start among the songs still to come, or -1
    val autoplayFrom: Int = -1,
    // shuffle's second tap: autoplay picks mixed in among the shuffled songs, marked in the queue
    val smartShuffle: Boolean = false,
    val smartPicks: Set<String> = emptySet(),
    val remote: Boolean = false,
    // the collection page whose play button made the queue, see QueueOrigin
    val origin: String? = null,
) {
    val durationSec: Int get() = if (isLive) 0 else timelineDurationSec.takeIf { it > 0 } ?: current.durationSec
    val skipButtons: Boolean get() = longFormSkipButtons && !isMix && !isLive &&
        com.aurora.music.data.LongForm.skips(current.id, maxOf(current.durationSec, durationSec), current.genre)
    // left on from music it would start a chapter over each time it ends, so its button stays beside the skips until it is off
    val repeatLeftOn: Boolean get() = skipButtons && repeat != RepeatMode.OFF
    val heardPitch: Int get() = if (keepPitch) pitch else 0
    val progress: Float get() = if (durationSec == 0) 0f else (positionSec / durationSec).coerceIn(0f, 1f)
    val isCurrentLiked: Boolean get() = likedIds.contains(current.id)
    val hasTrack: Boolean get() = current.id.isNotEmpty()
    // controlling another device keeps the bar, so there is always a way back
    val showsBar: Boolean get() = hasTrack || remote

    fun settled(): PlayerUiState = copy(positionSec = 0f)
}

private const val VOLUME_STEP = 0.1f

// what one press of a volume key does, 1 being louder and -1 quieter
fun PlayerController.stepVolume(direction: Int) = setVolume(volume.value + direction * VOLUME_STEP)

// the state without the playback position, for views that would otherwise recompose on every tick
val PlayerController.settledState: Flow<PlayerUiState> get() = state.map { it.settled() }.distinctUntilChanged()

interface PlayerController {
    val state: StateFlow<PlayerUiState>
    val outputs: StateFlow<List<AudioDevice>>
    val preferredOutput: StateFlow<String?>
    val exclusiveOutput: StateFlow<Boolean>
    val exclusiveAvailable: Boolean get() = true
    val volume: StateFlow<Float>
    val signalPath: StateFlow<SignalPath> get() = IdleSignalPath
    /** [signalPath] with the spectrum, which costs work for every sample as long as somebody looks. */
    val measuredPath: StateFlow<SignalPath> get() = signalPath
    /** Loudness is in both paths while somebody [looks][LoudnessWatch.look] at it. */
    val loudnessWatch: LoudnessWatch get() = NoLoudnessWatch
    /** the bit-perfect check runs while somebody looks at it, and [measuredPath] carries its result. */
    val proofWatch: LoudnessWatch get() = NoProofWatch
    val messages: Flow<String> get() = emptyFlow()
    val queueUndo: StateFlow<Long?> get() = NoQueueUndo
    fun undoQueueReplacement(token: Long) {}
    val video: StateFlow<com.aurora.music.desktop.video.VideoPlayer?> get() = kotlinx.coroutines.flow.MutableStateFlow(null)

    fun requestMusicVideo(canvas: Boolean, onResult: (String) -> Unit) {}
    fun setVideoVisible(visible: Boolean) {}
    fun setVideoQuality(height: Int?) {}

    // windows will not replace a file that is open, so a file being rewritten is let go of for the duration
    suspend fun <T> releasingFile(path: String, block: suspend () -> T): T = block()

    // what the listener starts, not the next song or autoplay
    val starts: Starts get() = Starts()

    fun playAll(songs: List<Song>, startIndex: Int = 0, collection: PlaybackCollectionIdentity? = null)
    fun play(song: Song)
    fun playCollection(kind: String, id: String, loaded: List<Song>, startIndex: Int?, total: Int) =
        playCollection(kind, id, loaded, startIndex, total, CollectionShuffle.OFF)
    fun playCollection(kind: String, id: String, loaded: List<Song>, startIndex: Int?, total: Int, mode: CollectionShuffle)
    fun shuffleCollection(kind: String, id: String, loaded: List<Song>, total: Int)
    fun shufflePlay(songs: List<Song>, collection: PlaybackCollectionIdentity? = null)
    // the songs that are in play at once. a player with a queue of its own adds the others when the library has been read
    fun playSongs(library: SongQueue, picked: Song? = null, shuffle: Boolean = false) {
        val index = picked?.let { song -> library.songs.indexOfFirst { it.id == song.id } } ?: 0
        if (picked != null && index < 0) play(picked) else if (shuffle) shufflePlay(library.songs) else playAll(library.songs, index)
    }
    fun startSonicRadio(seed: Song = state.value.current, onResult: (String) -> Unit = {})
    fun startAutoDj(seed: Song = state.value.current, onResult: (String) -> Unit = {})
    val aiDj: com.aurora.music.ai.DjMode? get() = null
    fun startAiDj(onResult: (String) -> Unit = {}) {}
    fun steerAiDj(text: String) {}
    fun switchAiDj() {}
    fun stopAiDj() {}
    fun aiDjListen(): Boolean = false
    fun aiDjHear() {}
    fun addToQueue(song: Song)
    fun playNext(song: Song)
    // while true, a device held in exclusive mode is open to the rest of the app
    fun shareOutput(share: Boolean) {}
    fun addToQueue(songs: List<Song>) = songs.forEach { addToQueue(it) }
    fun playNext(songs: List<Song>) = songs.asReversed().forEach { playNext(it) }
    fun jumpTo(index: Int)
    fun seekChapter(target: SpokenSeek) {}
    /** Starts [songId] over with its stream looked up again if it is the song playing now, as after its match changed. */
    fun reloadIfPlaying(songId: String) {}
    /** Plays [song] in place of the current one from the same moment: another source's copy, or itself after its match changed.
     *  With [replacing], only while the song with that id is still the current one. */
    fun swapCurrent(song: Song, replacing: String? = null) {}
    /** The song [song] was swapped in for, or [song] itself. */
    fun anchor(song: Song): Song = song
    fun removeFromQueue(index: Int)
    // hiding a song takes every queued copy of it out, the playing one included; the result puts them back
    fun dropFromQueue(hides: (Song) -> Boolean): () -> Unit {
        DroppedSongs(state.value.queue, hides).indices.asReversed().forEach(::removeFromQueue)
        return {}
    }
    fun clearQueue()
    fun moveQueueItem(from: Int, to: Int)
    fun saveQueueAsPlaylist(name: String, onResult: (String) -> Unit = {})
    fun togglePlay()
    fun play() { if (!state.value.isPlaying) togglePlay() }
    fun pause() { if (state.value.isPlaying) togglePlay() }
    fun seekTo(fraction: Float)
    fun next()
    fun previous()
    fun setShuffle(enabled: Boolean) { if (state.value.shuffle != enabled) toggleShuffle() }
    fun toggleShuffle()
    fun cycleRepeat()
    fun setRepeat(mode: RepeatMode) {}
    fun toggleLikeCurrent()
    fun refreshLikes(restart: Boolean = false)
    fun checkLiked(songs: List<Song>)
    // a long list as a whole, and the rows of it that are on screen
    fun checkLikedList(songs: List<Song>) = checkLiked(songs)
    fun checkVisibleLiked(songs: List<Song>) {}
    fun toggleLike(id: String, kind: String = "song")
    suspend fun likeOptions(song: Song): List<com.aurora.music.data.LikeOption> = emptyList()
    suspend fun setLikedOn(song: Song, option: com.aurora.music.data.LikeOption, liked: Boolean): List<com.aurora.music.data.LikeOption> = emptyList()
    fun likedSources(): List<com.aurora.music.data.LikedSource> = emptyList()
    fun setExpanded(value: Boolean)
    fun setSpeed(value: Float)
    // off, the pitch follows the speed like on a turntable
    fun setKeepPitch(keep: Boolean) {}
    fun setPitch(semitones: Int) {}
    fun resetSpeedPitch()
    fun setSleepTimer(minutes: Int)
    fun setSleepEndOfTrack()
    fun setPreferredDevice(deviceId: String?)
    fun setExclusiveOutput(enabled: Boolean)
    fun setVolume(value: Float)
    fun toggleMute() = setVolume(if (volume.value > 0f) 0f else DesktopSettings.DEFAULT_UNMUTE_VOLUME)
    fun stopPlayback()
}
