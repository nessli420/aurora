package com.aurora.music.explore

import com.aurora.music.data.compactCount
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.model.Song
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

enum class DigDial { SIMILARITY, POPULARITY, ENERGY, VOCALS, TEMPO }

// what the listener asks for, each from 1 to 100; null lets it be anything
data class DigDials(val similarity: Int = 70, val popularity: Int? = 30, val energy: Int? = null, val vocals: Int? = null, val tempo: Int? = null) {
    operator fun get(dial: DigDial): Int? = when (dial) {
        DigDial.SIMILARITY -> similarity
        DigDial.POPULARITY -> popularity
        DigDial.ENERGY -> energy
        DigDial.VOCALS -> vocals
        DigDial.TEMPO -> tempo
    }

    // how similar is always asked for, or there would be no song to start from
    fun with(dial: DigDial, value: Int?): DigDials = value?.coerceIn(1, 100).let { v ->
        when (dial) {
            DigDial.SIMILARITY -> copy(similarity = v ?: similarity)
            DigDial.POPULARITY -> copy(popularity = v)
            DigDial.ENERGY -> copy(energy = v)
            DigDial.VOCALS -> copy(vocals = v)
            DigDial.TEMPO -> copy(tempo = v)
        }
    }

    val asksSound: Boolean get() = energy != null || vocals != null || tempo != null
}

// how a song measures up on the dials; null is not known
data class DigTraits(val similarity: Int? = null, val popularity: Int? = null, val energy: Int? = null, val vocals: Int? = null, val bpm: Int? = null, val plays: Long? = null) {
    operator fun get(dial: DigDial): Int? = when (dial) {
        DigDial.SIMILARITY -> similarity
        DigDial.POPULARITY -> popularity
        DigDial.ENERGY -> energy
        DigDial.VOCALS -> vocals
        DigDial.TEMPO -> bpm?.let(DigScale::tempo)
    }
}

object DigScale {
    private const val SLOWEST = 60
    private const val FASTEST = 180
    private const val FEW = 300.0
    private const val DECADES = 7.0

    // 1 is a few hundred plays, 100 a few billion, and every step in between counts the same number of times more
    fun popularity(plays: Long): Int = (1 + 99 * log10(plays.coerceAtLeast(1) / FEW) / DECADES).roundToInt().coerceIn(1, 100)
    // the plays a dial stands for
    fun playsAt(popularity: Int): Double = FEW * 10.0.pow(DECADES * (popularity - 1) / 99)
    fun tempo(bpm: Int): Int = (1 + 99.0 * (bpm - SLOWEST) / (FASTEST - SLOWEST)).roundToInt().coerceIn(1, 100)
    // 950, 1.2K, 1.5M, 2.1B
    fun plays(count: Long): String = if (count < 1_000_000_000) compactCount(count.toInt()) else String.format(Locale.getDefault(), "%.1fB", count / 1e9)
    fun bpm(tempo: Int): Int = (SLOWEST + (tempo - 1) / 99.0 * (FASTEST - SLOWEST)).roundToInt()
}

// a place a liked song goes to
data class DigPlace(val kind: Kind, val source: String = "", val id: String = "", val title: String = "", val label: String = "", val art: String = "", val count: Int = 0) {
    // the hearts of a source, one of its playlists, or a new one of aurora's own made with the first song
    enum class Kind { LIKED, PLAYLIST, NEW }
    val key: String get() = "$kind|$source|$id|${if (kind == Kind.NEW) title else ""}"
}

// what became of a liked song in one place
enum class DigSaved { SAVING, SAVED, NOT_THERE, FAILED }

enum class DigStage { PICK, DIALS, DECK }

// a playlist, a mix, an album or an artist to start from in place of one song; [around] is what a new playlist with the finds is called
data class DigList(val kind: String, val id: String, val title: String, val art: String = "", val around: String = "") {
    // the others are no place to put songs, so their finds go where those of a single song go
    val isPlaylist: Boolean get() = kind != "album" && kind != "artist" && kind != MIX_KIND
}

// a song to say yes or no to
data class DigCard(val key: String, val song: Song, val traits: DigTraits = DigTraits(), val source: String = "",
    // the song of yours it was found next to, and how many radios away
    val near: Song? = null, val steps: Int = 1)

// a card that got its answer
data class DigAnswer(val card: DigCard, val liked: Boolean, val saved: Map<String, DigSaved> = emptyMap())

enum class DigEnd { NOTHING_LEFT, NO_ANSWER }

data class DigState(
    val stage: DigStage = DigStage.PICK,
    val seed: Song? = null,
    val list: DigList? = null,
    // the songs of the list are known, or can't be read
    val ready: Boolean = true,
    val listSize: Int = 0,
    val unread: Boolean = false,
    // it was started somewhere else in the app, so that is where back leads
    val fromElsewhere: Boolean = false,
    val seedTraits: DigTraits = DigTraits(),
    // the seed is still being measured
    val measuring: Boolean = false,
    val dials: DigDials = DigDials(),
    // null while they are being listed
    val places: List<DigPlace>? = null,
    val chosen: List<DigPlace> = emptyList(),
    val card: DigCard? = null,
    // what comes after a yes, and what after a no
    val ifLiked: DigCard? = null,
    val ifDisliked: DigCard? = null,
    val answers: List<DigAnswer> = emptyList(),
    // songs looked at so far
    val seen: Int = 0,
    val end: DigEnd? = null,
    // energy, vocals and tempo can't be measured on this connection
    val deaf: Boolean = false,
    val suggestions: List<Song>? = null,
) {
    val title: String get() = list?.title ?: seed?.title.orEmpty()
    val kept: List<Song> get() = answers.filter { it.liked }.map { it.card.song }
}
