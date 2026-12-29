package com.aurora.music.data

import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MusicBrainzRatings
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

// joins the matches, the saved ratings, both queues and both accounts for the screens
class RatingCenter(
    dir: File,
    private val scope: CoroutineScope,
    private val login: MusicBrainzLogin,
    listenBrainzAccount: Flow<ListenBrainzAccount>,
    private val lookUp: suspend (RatingSubject) -> RatingMatch,
    private val searchFor: suspend (RatingKind, String) -> List<RatingTarget>?,
    private val musicBrainz: (MusicBrainzLogin) -> MusicBrainzRatings = { MusicBrainzRatings(login = it) },
    private val listenBrainz: ListenBrainzClient = ListenBrainzClient(),
) : SongRatings {
    // who was signed in last, which a backup can't say
    private class Owners(val musicBrainz: String? = null, val listenBrainz: String? = null)

    private val gson = Gson()
    // public for the backup
    val saved = Ratings(dir)
    private val ownersFile = File(dir, "rating_accounts.json")
    private val owners = readStoreFile(ownersFile) { gson.fromJson(it.readText(), Owners::class.java) } ?: Owners()
    private val stars = Service(File(dir, "musicbrainz_stars.json"), STARS_AT_ONCE, 0..5, owners.musicBrainz, saved::setStars, saved::starsBelongTo, saved::forgetStars) { owner, items ->
        musicBrainz(LoginOf(owner)).send(items)
    }
    private val feelings = Service(File(dir, "listenbrainz_feelings.json"), 1, -1..1, owners.listenBrainz, saved::setFeeling, saved::feelingsBelongTo, saved::forgetFeelings) { owner, items ->
        val account = listener
        if (account.username != owner) SubmitResult.UNAUTHORIZED else items.single().let { listenBrainz.feedback(account.token, it.mbid, it.value) }
    }
    private val ownersWriter = StoreWriter(ownersFile, { file, bytes ->
        // never ahead of the clean-up, so one that was cut short is done again at the next start
        if (!flushRatings()) throw IOException("The ratings could not be saved")
        persistBackupFileAtomically(file, bytes)
    }) { gson.toJson(Owners(stars.owner, feelings.owner)).toByteArray(Charsets.UTF_8) }

    @Volatile private var listener = ListenBrainzAccount()
    private val lookups = ConcurrentHashMap<String, Deferred<RatingMatch>>()

    override val accounts: StateFlow<RatingAccounts> =
        combine(stars.account, feelings.account, login.refused, stars.queue.loginRefused, feelings.queue.loginRefused) { musicBrainz, listenBrainz, refused, starsRefused, feelingsRefused ->
            RatingAccounts(musicBrainz, listenBrainz, musicBrainz != null && (refused || starsRefused), listenBrainz != null && feelingsRefused)
        }.stateIn(scope, SharingStarted.Eagerly, RatingAccounts(stars.account.value, feelings.account.value))

    init {
        scope.launch { login.name.collectLatest(stars::follow) }
        // the same person signing in again changes nothing about the name
        scope.launch { login.refused.collect { if (it) stars.nameless() else stars.queue.loginChanged() } }
        scope.launch {
            // switching off listens says nothing about love and hate
            listenBrainzAccount.map { it.copy(enabled = true) }.distinctUntilChanged().collectLatest {
                listener = it
                feelings.follow(it.username.takeIf { _ -> it.token.isNotBlank() })
            }
        }
    }

    override fun known(subject: RatingSubject): RatingTarget? = saved.match(subject.filed)

    // goes on when the menu that asked is closed, so the sheet it opened gets the same answer
    override suspend fun find(subject: RatingSubject): RatingMatch = known(subject)?.let { RatingMatch.Found(it) } ?: synchronized(lookups) {
        lookups[subject.filed]?.takeIf { it.isActive } ?: scope.async { keep(subject, lookUp(subject)) }.also { lookup ->
            lookups[subject.filed] = lookup
            lookup.invokeOnCompletion { lookups.remove(subject.filed, lookup) }
        }
    }.await()

    // what was picked meanwhile wins
    private fun keep(subject: RatingSubject, match: RatingMatch): RatingMatch = synchronized(lookups) {
        known(subject)?.let { return RatingMatch.Found(it) }
        if (match is RatingMatch.Found) saved.setMatch(subject.filed, match.target)
        match
    }

    override suspend fun search(kind: RatingKind, text: String): List<RatingTarget>? = searchFor(kind, text)

    override fun choose(subject: RatingSubject, target: RatingTarget) = synchronized(lookups) { saved.setMatch(subject.filed, target) }

    override fun state(target: RatingTarget): Flow<RatingState> =
        combine(saved.saved, stars.queue.pending, feelings.queue.pending, stars.account, feelings.account) { kept, starsWaiting, feelingsWaiting, musicBrainz, listenBrainz ->
            val star = starsWaiting[target.mbid].takeIf { musicBrainz != null }
            val feeling = feelingsWaiting[target.mbid].takeIf { listenBrainz != null }
            RatingState(
                stars = if (musicBrainz == null) 0 else star?.value ?: kept.stars[target.mbid] ?: 0,
                feeling = if (listenBrainz == null) 0 else feeling?.value ?: kept.feelings[target.mbid] ?: 0,
                starsWaiting = star != null,
                feelingWaiting = feeling != null,
                community = kept.community[target.mbid],
            )
        }.distinctUntilChanged()

    override suspend fun refresh(target: RatingTarget): Unit = coroutineScope {
        launch {
            stars.refresh(target.mbid) {
                musicBrainz(LoginOf(stars.owner)).read(target)?.also { saved.setCommunity(target.mbid, it.community) }?.mine
            }
        }
        if (target.kind == RatingKind.SONG) launch {
            feelings.refresh(target.mbid) { feelings.account.value?.ifBlank { null }?.let { listenBrainz.feedbackOf(it, target.mbid) } }
        }
    }

    override fun rate(target: RatingTarget, stars: Int) = this.stars.give(target, stars)

    override fun feel(target: RatingTarget, feeling: Int) {
        if (target.kind == RatingKind.SONG) feelings.give(target, feeling)
    }

    // for an app that is about to close
    fun flushNow(): Boolean = listOf(ownersWriter.flushNow(), flushRatings()).all { it }

    private fun flushRatings() = listOf(saved.flushNow(), stars.queue.flushNow(), feelings.queue.flushNow()).all { it }

    // "÷" and "×" leave nothing in the key that tells them apart
    private val RatingSubject.filed: String get() = if (recordingKey(title).isBlank()) "$key|${title.trim().lowercase()}" else key

    // no token when somebody else signed in meanwhile, so ratings can't end up on their profile
    private inner class LoginOf(private val owner: String?) : MusicBrainzLogin by login {
        override suspend fun token(): String? = login.token()?.takeIf { login.name.first() == owner }
    }

    // stars or feelings: what waits, and for whom
    private inner class Service(
        file: File,
        batch: Int,
        private val range: IntRange,
        @Volatile var owner: String?,
        private val save: (String, Int) -> Unit,
        private val belongTo: (String) -> Unit,
        private val forget: () -> Unit,
        private val send: suspend (String?, List<PendingRating>) -> SubmitResult,
    ) {
        // until the settings are read it is whoever was signed in last
        val account = MutableStateFlow(owner?.trim())
        @Volatile private var seen = false
        val queue = RatingQueue(scope, file, ready = { seen && owner != null && owner == account.value }, batch = batch, send = ::deliver)
        // the newest question for each song or album, gone once its answer would be out of date
        private val asked = HashMap<String, Any>()

        private suspend fun deliver(items: List<PendingRating>): SubmitResult {
            saved.flushNow()
            val owner = owner
            // some can be gone by now, because they were replaced or somebody else signed in
            val current = items.filter { it.value in range && it == queue.waiting(it.mbid) }
            return if (current.isEmpty()) SubmitResult.SENT else send(owner, current)
        }

        fun give(target: RatingTarget, value: Int) = synchronized(this) {
            if (value in range && account.value != null) {
                asked -= target.mbid
                save(target.mbid, value)
                queue.put(PendingRating(target.kind, target.mbid, value))
            }
        }

        // [ask] answers null when it couldn't be told
        suspend fun refresh(mbid: String, ask: suspend () -> Int?) {
            // one more try for what a refused login left waiting
            queue.flush()
            val question = Any()
            synchronized(this) { if (queue.waiting(mbid) == null) asked[mbid] = question }
            val value = ask()
            synchronized(this) {
                if (asked[mbid] !== question) return
                asked -= mbid
                if (value != null && value in range) save(mbid, value)
            }
        }

        suspend fun follow(name: String?) {
            if (name == null && !seen) {
                // maybe the settings just aren't read yet, so this only hides the ratings for now
                account.value = null
                delay(START_MS)
            }
            settle(name)
            ownersWriter.flushNow()
            queue.loginChanged()
        }

        private fun settle(name: String?) = synchronized(this) {
            val before = owner
            // signed in without a name yet, so what is here waits until it comes
            val unsure = name == "" && before != null
            // it got its name later
            val named = name != null && before == ""
            if (!unsure && !named && !name.equals(before, ignoreCase = true)) {
                queue.clear()
                asked.clear()
                // a backup can have brought some while nobody was signed in, and they wait for their owner
                if (before != null) forget()
            }
            if (!name.isNullOrEmpty()) belongTo(name)
            if (!unsure && name != before) {
                owner = name
                ownersWriter.changed()
            }
            account.value = name
            if (name != null) seen = true
        }

        // refused before its name was known, so whoever signs in next may be somebody else
        fun nameless() = synchronized(this) {
            if (owner == "") {
                owner = LOST_NAME
                ownersWriter.changed()
            }
        }
    }

    private companion object {
        const val STARS_AT_ONCE = 50
        const val START_MS = 30_000L
        // blank, which no real name is
        const val LOST_NAME = " "
    }
}
