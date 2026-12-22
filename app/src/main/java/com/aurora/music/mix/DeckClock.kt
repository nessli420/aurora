package com.aurora.music.mix

import kotlin.math.abs

/** A song of a mix as its player has it. All seconds are those of the mix. */
internal interface ClockedDeck {
    val clip: MixClip
    val started: Boolean
    /** What its first sample belongs to. */
    val from: Double
    /** What its track plays now, or null where that can't be told to the sample. */
    val playingSec: Double?
}

/**
 * The time of a mix, given by the song that has played the longest. The others begin by it and catch up with it.
 * Every track is looked at once at a time: it moves on by some 20 ms, so two looks at the same one can differ by that much.
 */
internal class DeckClock<D : ClockedDeck> {
    private var deck: D? = null
    private var playing = emptyMap<D, Double?>()
    private var sec: Double? = null

    /** The second of the mix whatever starts or changes now belongs to. */
    var ahead = 0.0
        private set

    /** The song that gives the time, or null while none of the [active] ones has started. */
    fun leader(active: List<D>): D? {
        if (deck?.started != true || deck !in active) deck = active.filter { it.started }.minByOrNull { it.clip.startSec }
        return deck
    }

    fun look(decks: List<D>, active: List<D>, position: Float) {
        playing = decks.filter { it.started }.associateWith { it.playingSec }
        // after a skip nothing plays yet, and the song that can begin first leads
        val now = if (deck == null) active.minOfOrNull { it.from } else playing[deck]
        sec = now?.takeIf { abs(it - position) < 1 }
        // what a track plays now is heard some 50 to 100 ms later, and the phone mixes about 20 ms at a time
        ahead = sec?.plus(.02) ?: position.toDouble()
    }

    /** Whether the song's turn has come, and that of its first sample, which can be up to a tenth of a second later. */
    fun due(deck: D) = ahead >= deck.clip.startSec && (sec == null || ahead >= deck.from)

    /** How many seconds the song has to catch up, less than 0 where it is ahead. */
    fun late(deck: D): Double = (sec ?: return 0.0).minus(playing[deck] ?: return 0.0).takeIf { abs(it) < .25 } ?: 0.0
}
