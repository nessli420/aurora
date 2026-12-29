package com.aurora.music.ui.rating

import com.aurora.music.data.Before
import com.aurora.music.data.CommunityRating
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal object RatingSample {
    val song = RatingSubject(RatingKind.SONG, "Tidewater", "Mara Quinn", "Low Winter Sun", 193)
    val album = RatingSubject(RatingKind.ALBUM, "Low Winter Sun", "Mara Quinn")
    val edit = RatingSubject(RatingKind.SONG, "Tidewater (Night Drive Edit)", "Kestrel & Vane")
    val both = RateRequest(song, album)
    val songTarget = RatingTarget(RatingKind.SONG, "s1", "Tidewater", "Mara Quinn", "Low Winter Sun", 2014, 193)
    val albumTarget = RatingTarget(RatingKind.ALBUM, "a1", "Low Winter Sun", "Mara Quinn", year = 2014)
    val versions = listOf(
        songTarget,
        RatingTarget(RatingKind.SONG, "s2", "Tidewater", "Mara Quinn", "Live in Galway", 2016, 242, "live"),
        RatingTarget(RatingKind.SONG, "s3", "Tidewater", "Mara Quinn", "Harbour Lights", 2015, 348, "remix"),
        RatingTarget(RatingKind.SONG, "s4", "Tidewater", "Mara Quinn", "Early Tapes", 2012, 200, "demo"),
    )
    val searched = listOf(
        songTarget,
        RatingTarget(RatingKind.SONG, "s5", "Tidewater, Pt. 2", "Mara Quinn & The Harbour Orchestra", "Live in Galway", 2016, 301, "live"),
        RatingTarget(RatingKind.SONG, "s6", "Tidewater", "Kestrel & Vane", "", 0, 0, "karaoke"),
    )
    val community = CommunityRating(3.9f, 16)
    val stars = RatingAccounts(musicBrainz = "alex")
    val feelings = RatingAccounts(listenBrainz = "alex")
    val everything = RatingAccounts("alex", "alex")
}

// ratings that answer from memory; a match that isn't given is never found
internal class StillRatings(
    accounts: RatingAccounts = RatingSample.stars, val found: Map<RatingSubject, RatingMatch> = emptyMap(), private val states: Map<String, RatingState> = emptyMap(),
    var results: List<RatingTarget>? = RatingSample.searched, private val known: Boolean = false, private val sends: Boolean = true,
) : SongRatings {
    override val accounts = MutableStateFlow(accounts)
    val asked = mutableListOf<String>()
    private val none = mutableSetOf<RatingSubject>()
    private val live = HashMap<String, MutableStateFlow<RatingState>>()

    override fun known(subject: RatingSubject) = (found[subject] as? RatingMatch.Found)?.target.takeIf { known }
    override fun isMissing(subject: RatingSubject) = subject in none
    override suspend fun find(subject: RatingSubject): RatingMatch { asked += "find ${subject.title}"; return found[subject] ?: CompletableDeferred<RatingMatch>().await() }
    override suspend fun search(kind: RatingKind, text: String): List<RatingTarget>? { asked += "search $text"; return results }
    override suspend fun versions(subject: RatingSubject): List<RatingTarget>? { asked += "versions ${subject.title}"; return (found[subject] as? RatingMatch.Unclear)?.options.orEmpty().takeIf { results != null || it.isNotEmpty() } }
    override fun choose(subject: RatingSubject, target: RatingTarget) { asked += "choose ${subject.title} ${target.mbid}"; none -= subject }
    override fun chooseNone(subject: RatingSubject) { asked += "none ${subject.title}"; none += subject }
    fun of(mbid: String) = live.getOrPut(mbid) { MutableStateFlow(states[mbid] ?: RatingState()) }
    override fun state(target: RatingTarget): Flow<RatingState> = of(target.mbid)
    override suspend fun refresh(target: RatingTarget) { asked += "refresh ${target.mbid}" }
    override fun rate(target: RatingTarget, stars: Int) = give("rate", target, stars)
    override fun feel(target: RatingTarget, feeling: Int) = give("feel", target, feeling)

    // what each version had, by what was done to it, as everything is read here
    private val before = HashMap<Pair<String, String>, Before>()
    private fun has(what: String, target: RatingTarget) = of(target.mbid).value.let { if (what == "rate") it.stars else it.feeling }
    private fun give(what: String, target: RatingTarget, value: Int) {
        before[what to target.mbid] = (before[what to target.mbid] ?: has(what, target).let { Before(target.kind, it, it) }).given(value)
        asked += "$what ${target.mbid} $value"
        of(target.mbid).update { if (what == "rate") it.copy(stars = value, starsWaiting = !sends) else it.copy(feeling = value, feelingWaiting = !sends) }
    }
    override fun correct(from: RatingTarget, to: RatingTarget?) {
        if (from.mbid != to?.mbid) for (what in listOf("rate", "feel")) {
            val had = before[what to from.mbid] ?: continue
            val given = has(what, from)
            had.back(given)?.let { give(what, from, it) }
            before -= what to from.mbid
            if (to == null || given == 0 || had.undone(given)) continue
            before[what to to.mbid] = has(what, to).let { Before(to.kind, it, it, moved = true) }
            give(what, to, given)
        }
    }
}
