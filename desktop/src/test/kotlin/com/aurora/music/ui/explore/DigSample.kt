package com.aurora.music.ui.explore

import com.aurora.music.explore.DigAnswer
import com.aurora.music.explore.DigCard
import com.aurora.music.explore.DigDial
import com.aurora.music.explore.DigDials
import com.aurora.music.explore.DigList
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigPlace
import com.aurora.music.explore.DigSaved
import com.aurora.music.explore.DigStage
import com.aurora.music.explore.DigState
import com.aurora.music.explore.DigTraits
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.explore.RelatedModel
import com.aurora.music.explore.RelatedPage
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update

// a dig that stands still, with cards enough to swipe through
internal class DigSample(art: List<String> = emptyList()) {
    private val explore = ExploreSample(art)
    val seed: Song = explore.map[0].songs[0]
    val near: Song = explore.map[7].songs[0]
    val cards = explore.map.drop(6).flatMap { it.songs }.mapIndexed { i, song ->
        DigCard(ExploreEngine.trackKey(song), song, DigTraits(88 - i * 3, 12 + i * 4, 22 + (i * 17) % 70, (i * 29) % 90 + 4, 74 + (i * 13) % 90, 2_140L * (i + 1) * (i + 1)), explore.sources[i % 4].label, if (i % 3 == 1) near else seed, 1 + i % 3)
    }
    val places = listOf(
        DigPlace(DigPlace.Kind.LIKED, "youtube", label = "YouTube Music"),
        DigPlace(DigPlace.Kind.LIKED, "spotify", label = "Spotify"),
        DigPlace(DigPlace.Kind.PLAYLIST, "spotify", "p1", "Late Night Drive", "Spotify", art.getOrElse(3) { "" }, 84),
        DigPlace(DigPlace.Kind.PLAYLIST, "spotify", "p2", "Songs to send to nobody in particular, volume three", "Spotify", art.getOrElse(4) { "" }, 212),
        DigPlace(DigPlace.Kind.PLAYLIST, "navidrome", "p3", "Kitchen", "Navidrome", "", 31),
        DigPlace(DigPlace.Kind.PLAYLIST, "aurora", "p4", "Everything Mixed", "Aurora", art.getOrElse(6) { "" }, 17),
    )
    val traits = DigTraits(100, 58, 34, 71, 96, 4_812_000)
    val pick = DigState(suggestions = explore.listens.map { it.song }.take(18), places = places)
    val dials = DigState(DigStage.DIALS, seed, seedTraits = traits, dials = DigDials(70, 12, energy = 30), places = places, chosen = listOf(places[0], places[2]))
    val deck = dials.copy(stage = DigStage.DECK, card = cards[0], ifLiked = cards[1], ifDisliked = cards[2], seen = 214)
    val later = deck.copy(card = cards[7], ifLiked = cards[8], ifDisliked = cards[9], answers = listOf(true, false, false, true, true, false, true).mapIndexed { i, liked ->
        DigAnswer(cards[i], liked, if (!liked) emptyMap() else mapOf(places[0].key to DigSaved.SAVED, places[2].key to when (i) { 6 -> DigSaved.SAVING; 3 -> DigSaved.NOT_THERE; else -> DigSaved.SAVED }))
    })
}

// related songs, artists and albums that are there at once, unless [page] says otherwise
internal class StillRelated(private val page: RelatedPage) : RelatedModel {
    constructor(sample: DigSample, art: List<String> = emptyList()) : this(RelatedPage(sample.cards.map { it.song },
        sample.cards.map { it.song }.distinctBy { it.artist }.mapIndexed { i, song -> Artist(song.artistId, song.artist, art.getOrElse(i % art.size.coerceAtLeast(1)) { "" }, 0) },
        sample.cards.take(6).map { it.song }.map { Album(it.albumId, it.album, sample.seed.artist, it.artworkUrl, 2024, 9, 2100) }, waiting = false))
    override fun of(song: Song): Flow<RelatedPage> = flowOf(page)
    override fun of(list: DigList): Flow<RelatedPage> = flowOf(page)
    override fun sourceOf(song: Song) = "YouTube Music"
}

internal class StillDig(start: DigState, private val sample: DigSample) : DigModel {
    override val state = MutableStateFlow(start)
    val asked = mutableListOf<String>()
    private var next = 3

    override fun open() { asked += "open" }
    override fun find(query: String): Flow<List<Song>> = flowOf(sample.cards.map { it.song }.filter { it.title.contains(query, true) })
    override fun start(song: Song, elsewhere: Boolean) { asked += "start ${song.title}"; state.update { sample.dials.copy(seed = song, fromElsewhere = elsewhere) } }
    override fun start(list: DigList) { asked += "start ${list.title}"; state.update { sample.dials.copy(seed = null, list = list, listSize = 24, fromElsewhere = true) } }
    override fun pick() { asked += "pick"; state.update { it.copy(stage = DigStage.PICK) } }
    override fun set(dial: DigDial, value: Int?) = state.update { it.copy(dials = it.dials.with(dial, value)) }
    override fun choose(places: List<DigPlace>) = state.update { it.copy(chosen = places) }
    override fun dig() { asked += "dig"; state.update { it.copy(stage = DigStage.DECK, card = sample.cards[0], ifLiked = sample.cards[1], ifDisliked = sample.cards[2], seen = 214) } }
    override fun answer(liked: Boolean) {
        asked += (if (liked) "yes " else "no ") + state.value.card?.song?.title
        state.update { s ->
            val card = s.card ?: return
            val coming = sample.cards.getOrNull(next++)
            s.copy(card = if (liked) s.ifLiked else s.ifDisliked, ifLiked = coming, ifDisliked = sample.cards.getOrNull(next++), answers = s.answers + DigAnswer(card, liked))
        }
    }
    override fun undo() { asked += "undo"; state.update { it.copy(card = it.answers.last().card, answers = it.answers.dropLast(1), end = null) } }
    override fun retry() { asked += "retry" }
    override fun back(): Boolean = when (state.value.stage) {
        DigStage.PICK -> false
        DigStage.DIALS -> !state.value.fromElsewhere && run { state.update { it.copy(stage = DigStage.PICK) }; true }
        DigStage.DECK -> { state.update { it.copy(stage = DigStage.DIALS) }; true }
    }
    override fun sourceOf(song: Song) = "YouTube Music"
}
