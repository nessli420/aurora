package com.aurora.music.data

import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MusicBrainzRatings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.flow.flowOf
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
    // while this is off the stars wait
    sendStars: Flow<Boolean> = flowOf(true),
    // love and hate leave room for listens, which go to the same service
    feelingPauseMs: Long = 1_000,
    // asks the server of a song for the ids that its lists leave out
    private val serverIds: suspend (RatingSubject) -> RatingSubject = { it },
    // the server that the id of a song or album is from, null when it can't be told
    private val serverOf: (String) -> String? = { "" },
    // tells which files are still there
    private val device: LocalCatalog? = null,
) : SongRatings {
    // public for the backup; never ahead of the queues on disk, or a killed app shows a rating that is never sent
    val saved: Ratings = Ratings(dir) { file, bytes ->
        if (!flushQueues()) throw IOException("What waits could not be saved")
        persistBackupFileAtomically(file, bytes)
    }
    private val stars: Service = Service(File(dir, "musicbrainz_stars.json"), STARS_AT_ONCE, 0, 0..5, { sending }, { saved.saved.value.musicBrainz }, { saved.saved.value.stars }, saved::setStars, { saved.saved.value.starsBefore }, saved::setStarsBefore, saved::starsBelongTo, saved::forgetStars) { asker, items ->
        musicBrainz(LoginOf(asker)).send(items)
    }
    private val feelings: Service = Service(File(dir, "listenbrainz_feelings.json"), 1, feelingPauseMs, -1..1, { true }, { saved.saved.value.listenBrainz }, { saved.saved.value.feelings }, saved::setFeeling, { saved.saved.value.feelingsBefore }, saved::setFeelingBefore, saved::feelingsBelongTo, saved::forgetFeelings) { asker, items ->
        val account = listener
        if (!samePerson(account.username, asker.name)) SubmitResult.UNAUTHORIZED else items.single().let { listenBrainz.feedback(account.token, it.mbid, it.value) }
    }

    @Volatile private var listener = ListenBrainzAccount()
    // off until the setting is read
    @Volatile private var sending = false

    private class Lookup(val match: Deferred<RatingMatch>) { var waiting = 0 }
    private val lookups = HashMap<RatingSubject, Lookup>()
    // what musicbrainz doesn't have or can't tell apart, for this run of the app
    private val unsure = ConcurrentHashMap<RatingSubject, RatingMatch>()
    // new ids by the old ones, which an open sheet or menu still has
    private val merged = ConcurrentHashMap<String, String>()
    // asks the website again for as long as the sheet is open
    @Volatile private var asking: Job? = null

    override val accounts: StateFlow<RatingAccounts> =
        combine(stars.account, feelings.account, login.refused, stars.queue.loginRefused, feelings.queue.loginRefused) { musicBrainz, listenBrainz, refused, starsRefused, feelingsRefused ->
            RatingAccounts(musicBrainz, listenBrainz, musicBrainz != null && (refused || starsRefused), listenBrainz != null && feelingsRefused)
        }.stateIn(scope, SharingStarted.Eagerly, RatingAccounts(stars.account.value, feelings.account.value))

    // for the settings page
    val waitingStars: Flow<Int> = combine(stars.queue.pending, stars.account) { waiting, name -> if (name == null) 0 else waiting.size }.distinctUntilChanged()

    init {
        stars.showWaiting()
        feelings.showWaiting()
        scope.launch { sendStars.distinctUntilChanged().collect { sending = it; stars.queue.flush() } }
        scope.launch { login.name.collect(stars::follow) }
        // the same person signing in again changes nothing about the name
        scope.launch { login.refused.collect { if (!it) stars.queue.loginChanged() } }
        // a login whose name is missing asks for it again whenever a token is wanted
        scope.launch {
            combine(login.name, login.refused) { name, refused -> name == "" && !refused }.distinctUntilChanged().collectLatest { nameless ->
                while (nameless) { try { login.token() } catch (_: IOException) {}; delay(NAME_MS) }
            }
        }
        scope.launch {
            // switching off listens says nothing about love and hate
            listenBrainzAccount.map { it.copy(enabled = true) }.distinctUntilChanged().collect {
                listener = it
                feelings.follow(it.username.takeIf { _ -> it.token.isNotBlank() })
            }
        }
    }

    override fun known(subject: RatingSubject): RatingTarget? = (answer(subject) as? RatingMatch.Found)?.target

    override fun isMissing(subject: RatingSubject): Boolean = answer(subject) == RatingMatch.Missing

    private fun answer(subject: RatingSubject): RatingMatch? =
        saved.known(seen(subject))?.target?.let { if (it.mbid == NO_MATCH) RatingMatch.Missing else RatingMatch.Found(it) } ?: unsure[subject]?.let(::current)

    private fun seen(subject: RatingSubject) = Seen(subject, subject.itemId.takeIf { it.isNotEmpty() }?.let(serverOf), device)

    // goes on for a moment when the menu that asked is closed, so the sheet it opened gets the same answer
    override suspend fun find(subject: RatingSubject): RatingMatch {
        val lookup = synchronized(lookups) {
            answer(subject)?.let { return it }
            (lookups[subject]?.takeIf { it.match.isActive } ?: Lookup(scope.async { look(subject) }).also { lookups[subject] = it }).also { it.waiting++ }
        }
        try {
            return lookup.match.await()
        } finally {
            synchronized(lookups) { if (--lookup.waiting == 0) scope.launch { delay(LINGER_MS); drop(subject, lookup) } }
        }
    }

    // or closed menus would use up the one request a second
    private fun drop(subject: RatingSubject, lookup: Lookup) = synchronized(lookups) {
        if (lookup.waiting == 0) {
            lookup.match.cancel()
            lookups.remove(subject, lookup)
        }
    }

    private suspend fun look(subject: RatingSubject): RatingMatch {
        val told = serverIds(subject)
        val seen = seen(told)
        val match = if (saved.known(seen, asked = seen.ids.isEmpty()) == null) current(lookUp(told)) else null
        return synchronized(lookups) {
            // what was picked meanwhile wins
            answer(subject)?.let { return it }
            if (match is RatingMatch.Unclear || match == RatingMatch.Missing) unsure[subject] = match
            // the names only count when an id led nowhere
            val target = saved.known(seen, asked = match !is RatingMatch.Found && match != RatingMatch.Unreachable)?.target ?: (match as? RatingMatch.Found)?.target
            if (target != null) saved.setMatch(seen, target, offered = match is RatingMatch.Found)
            answer(subject) ?: RatingMatch.Unreachable
        }
    }

    override suspend fun search(kind: RatingKind, text: String): List<RatingTarget>? = searchFor(kind, text)

    override suspend fun versions(subject: RatingSubject): List<RatingTarget>? = when (val match = current(unsure[subject] ?: lookUp(serverIds(subject)))) {
        is RatingMatch.Unclear -> match.options.also { unsure[subject] = match }
        RatingMatch.Unreachable -> null
        else -> emptyList()
    }

    override fun choose(subject: RatingSubject, target: RatingTarget) = synchronized(lookups) {
        val now = current(target)
        saved.setMatch(seen(subject), now, picked = true, offered = (unsure[subject]?.let(::current) as? RatingMatch.Unclear)?.options.orEmpty().any { it.mbid == now.mbid })
    }

    override fun chooseNone(subject: RatingSubject) = choose(subject, RatingTarget(subject.kind, NO_MATCH, subject.title, subject.artist, subject.album))

    override fun state(target: RatingTarget): Flow<RatingState> =
        combine(saved.saved, stars.queue.pending, feelings.queue.pending, stars.account, feelings.account) { kept, starsWaiting, feelingsWaiting, musicBrainz, listenBrainz ->
            val mbid = idOf(target.mbid)
            val star = starsWaiting[mbid].takeIf { musicBrainz != null }
            val feeling = feelingsWaiting[mbid].takeIf { listenBrainz != null }
            val stars = if (musicBrainz == null) 0 else star?.value ?: kept.stars[mbid] ?: 0
            RatingState(
                stars = stars,
                feeling = if (listenBrainz == null) 0 else feeling?.value ?: kept.feelings[mbid] ?: 0,
                starsWaiting = star != null,
                feelingWaiting = feeling != null,
                community = kept.community[mbid]?.let { if (musicBrainz == null) it.copy(mine = null) else it.with(stars) },
                starsTurnedDown = mbid in this.stars.turnedDown,
                feelingTurnedDown = mbid in feelings.turnedDown,
            )
        }.distinctUntilChanged()

    override suspend fun refresh(target: RatingTarget): Unit = coroutineScope {
        val mbid = idOf(target.mbid)
        val song = target.kind == RatingKind.SONG
        val feeling = async { song && feelings.refresh(mbid) { feelings.account.value?.let { listenBrainz.feedbackOf(it, mbid) } } }
        val asker = stars.asker()
        stars.refresh(mbid) {
            musicBrainz(LoginOf(asker)).read(target.copy(mbid = mbid))?.also { read ->
                if (read.mbid != mbid) {
                    // what listenbrainz says about the old id moves too
                    val told = feeling.await()
                    val listener = feelings.account.value.takeIf { song }
                    move(target.kind, mbid, read.mbid, listener, listener?.takeIf { told }?.let { listenBrainz.feedbackOf(it, read.mbid) })
                }
                // somebody else can be here by now
                synchronized(stars) { saved.setCommunity(idOf(mbid), read.community?.copy(mine = read.mine.takeIf { samePerson(stars.owner(), asker.name) })) }
            }?.mine
        }
    }

    private fun idOf(mbid: String) = merged[mbid] ?: mbid

    private fun current(target: RatingTarget) = target.copy(mbid = idOf(target.mbid))

    private fun current(match: RatingMatch): RatingMatch = when (match) {
        is RatingMatch.Found -> RatingMatch.Found(current(match.target))
        is RatingMatch.Unclear -> RatingMatch.Unclear(match.options.map(::current).distinctBy { it.mbid })
        else -> match
    }

    // musicbrainz put [from] together with [to]; all at once, as the sheet can close at any moment. [there] is what [listener] has for the new id on listenbrainz, null when it can't tell
    private fun move(kind: RatingKind, from: String, to: String, listener: String?, there: Int?): Unit = synchronized(stars) { synchronized(feelings) {
        if (idOf(from) == to) return
        val had = feelings.before()[from]
        val now = saved.saved.value.feelings[from] ?: 0
        val waits = feelings.queue.waiting(from) != null && had == null
        val kept = there.takeIf { feelings.account.value == listener }
        // a love or hate that listenbrainz can't tell now would be lost, so the old id stays until it can; one that still waits is newer anyway
        if (kept == null && !waits && (listener != null || now != 0)) return
        // what the open sheet gave is newer than both, so it comes off first and goes on top of them again
        if (had != null) {
            feelings.queue.drop(from)
            saved.setFeeling(from, had.back(now) ?: now)
            feelings.note(from, null)
        }
        val feeling = saved.saved.value.feelings[from]
        val given = had != null || feeling != null && (feeling != 0 || waits)
        merged.replaceAll { _, id -> if (id == from) to else id }
        merged -= to
        merged[from] = to
        saved.move(from, to)
        stars.move(from, to)
        // without a feeling only the end of an earlier move can wait there
        if (feeling != null) feelings.move(from, to)
        // listenbrainz keeps both ids apart, so love and hate are given to the new one and taken from the old one
        if (feelings.queue.waiting(to) == null) {
            if (feeling != null && feeling != 0 && kept == 0) feelings.put(kind, to, feeling) else if (kept != null) saved.setFeeling(to, kept)
        }
        if (had != null && now != 0 && !had.undone(now)) {
            feelings.note(to, had.copy(there = saved.saved.value.feelings[to] ?: 0))
            feelings.put(kind, to, now)
        }
        if (given) feelings.put(kind, from, 0)
    } }

    override fun rate(target: RatingTarget, stars: Int) = this.stars.give(target, stars)

    override fun feel(target: RatingTarget, feeling: Int) {
        if (target.kind == RatingKind.SONG) feelings.give(target, feeling)
    }

    override fun sheet(open: Boolean) {
        asking?.cancel()
        stars.sheet(open)
        feelings.sheet(open)
        asking = if (!open) null else scope.launch {
            var wait = AGAIN_MS
            while (true) { delay(wait); readWhatWaits(); wait = minOf(wait * 2, AGAIN_AT_MOST_MS) }
        }
    }

    private suspend fun readWhatWaits() = (stars.unread() + feelings.unread()).distinctBy { it.mbid }.forEach {
        if (!stars.asks(it.mbid) && !feelings.asks(it.mbid)) refresh(RatingTarget(it.kind, it.mbid, "", ""))
    }

    override fun correct(from: RatingTarget, to: RatingTarget?) {
        stars.correct(from, to)
        feelings.correct(from, to)
    }

    // for a connection that is back
    fun flush() {
        stars.queue.flush()
        feelings.queue.flush()
        scope.launch { readWhatWaits() }
    }

    // for a new musicbrainz sign-in, as one by the same person can look like no change at all
    fun signedIn() = stars.queue.loginChanged()

    fun listenerSignedIn() = feelings.queue.loginChanged()

    // for an app that is about to close
    fun flushNow(): Boolean = listOf(saved.flushNow(), flushQueues()).all { it }

    private fun flushQueues() = listOf(stars.queue.flushNow(), feelings.queue.flushNow()).all { it }

    // [turn] tells two sign-ins by the same person apart when somebody else was here in between
    private class Asker(val name: String?, val turn: Int)

    // no token when somebody else signed in meanwhile, so ratings can't end up on their profile
    private inner class LoginOf(private val asker: Asker) : MusicBrainzLogin by login {
        override suspend fun token(): String? = login.token()?.takeIf { samePerson(login.name.first(), asker.name) && stars.turn == asker.turn }
    }

    // stars or feelings: what waits, and for whom
    private inner class Service(
        file: File,
        batch: Int,
        // between two requests, 0 where they have a limit of their own
        private val pauseMs: Long,
        private val range: IntRange,
        private val wanted: () -> Boolean,
        // whose ratings are saved here
        val owner: () -> String?,
        private val values: () -> Map<String, Int>,
        private val save: (String, Int?) -> Unit,
        // of what the open sheet gave others
        val before: () -> Map<String, Before>,
        val note: (String, Before?) -> Unit,
        private val belongTo: (String) -> Unit,
        private val forget: () -> Unit,
        private val send: suspend (Asker, List<PendingRating>) -> SubmitResult,
    ) {
        // null while not connected; until the settings are read it is whoever was signed in last
        val account = MutableStateFlow(owner())
        // somebody is signed in, so an empty account after this is a sign-out
        @Volatile private var seen = false
        // goes up whenever somebody leaves
        @Volatile var turn = 0
            private set
        val queue = RatingQueue(scope, file, ready = { seen && wanted() && account.value != null && samePerson(account.value, owner()) }, batch = batch, held = ::unread, send = ::deliver)
        // the questions about each song or album that are on their way, gone once their answers would be out of date
        private val asked = HashMap<String, Set<Any>>()
        // what is saved for these is on the website, or will be once it is sent
        private val read = HashSet<String>()
        @Volatile private var open = false
        // by mbid, until another one is given; it only changes together with what waits
        val turnedDown: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile private var sentAt = System.nanoTime() - pauseMs * 1_000_000

        fun asker() = synchronized(this) { Asker(owner(), turn) }

        private suspend fun deliver(items: List<PendingRating>): SubmitResult {
            delay(pauseMs - (System.nanoTime() - sentAt) / 1_000_000)
            // one was replaced or somebody else signed in; leaving it out would count it as sent once it goes back to this value
            val asker = synchronized(this) { if (items.all { it == queue.waiting(it.mbid) }) asker() else return SubmitResult.RETRY }
            saved.flushNow()
            val fit = items.filter { it.value in range }
            sentAt = System.nanoTime()
            val result = if (fit.isEmpty()) SubmitResult.SENT else send(asker, fit)
            if (result == SubmitResult.REJECTED && items.size == 1) {
                // it isn't on the profile and never will be
                synchronized(this) { items.single().let { if (it == queue.waiting(it.mbid)) { save(it.mbid, 0); turnedDown += it.mbid; read -= it.mbid } } }
                saved.flushNow()
            }
            return result
        }

        // the app can have been killed before the newest ones were saved with the others
        fun showWaiting() = queue.pending.value.values.forEach { if (owner() != null && it.value in range) save(it.mbid, it.value) }

        fun give(target: RatingTarget, value: Int): Unit = synchronized(this) {
            if (value !in range || account.value == null) return
            val mbid = idOf(target.mbid)
            val here = values()[mbid]
            val had = before()[mbid] ?: Before(target.kind, here, if (mbid in read || queue.waiting(mbid) != null) here ?: 0 else null).takeIf { open }
            if (had != null) note(mbid, had.given(value))
            put(target.kind, mbid, value)
        }

        // callers hold the lock
        fun put(kind: RatingKind, mbid: String, value: Int) {
            // the answer is still what was there before one that isn't sent
            if (!unread(mbid)) asked -= mbid
            turnedDown -= mbid
            read += mbid
            queue.put(PendingRating(kind, mbid, value))
            save(mbid, value)
        }

        // given in the open sheet, but what the website had isn't known, so sending it could lose an older one for good
        fun unread(mbid: String) = before()[mbid]?.let { it.there == null } == true

        fun unread() = before().keys.filter(::unread).mapNotNull(queue::waiting)

        fun asks(mbid: String) = synchronized(this) { !asked[mbid].isNullOrEmpty() }

        fun sheet(open: Boolean) = synchronized(this) {
            this.open = open
            if (!open) before().forEach { (mbid, had) ->
                val now = values()[mbid] ?: 0
                if (had.undone(now)) giveBack(mbid, had, now)
                asked -= mbid
                note(mbid, null)
                queue.flush()
            }
        }

        // callers hold the lock; one that never went out is only dropped, as the website still has what it had
        private fun giveBack(mbid: String, had: Before, now: Int) {
            if (had.there != null) had.back(now)?.let { put(had.kind, mbid, it) } else {
                queue.drop(mbid)
                read -= mbid
                save(mbid, had.here)
            }
            note(mbid, null)
        }

        fun correct(from: RatingTarget, to: RatingTarget?): Unit = synchronized(this) {
            val wrong = idOf(from.mbid)
            val right = to?.let { idOf(it.mbid) }
            val had = before()[wrong]
            if (had == null || wrong == right || account.value == null) return
            val given = values()[wrong] ?: 0
            giveBack(wrong, had, given)
            // last, as both can be one song by now
            if (right != null && given != 0 && !had.undone(given)) {
                note(right, Before(from.kind, values()[right], queue.waiting(right)?.value, moved = true))
                put(from.kind, right, given)
            }
        }

        // callers hold the lock
        fun move(from: String, to: String) {
            val given = queue.waiting(from)
            val other = queue.waiting(to)
            val had = before()[from]
            if (had != null) note(to, if (other == null) had else had.copy(there = other.value))
            queue.move(from, to)
            // what the open sheet gave is newer than what waits for the other one
            if (had != null && given != null) queue.put(given.copy(mbid = to))
            note(from, null)
            showWaiting()
            asked.remove(from)?.let { if (queue.waiting(to) == null || unread(to)) asked[to] = asked[to].orEmpty() + it }
        }

        // callers hold the lock
        private fun learn(mbid: String, value: Int) {
            val had = before()[mbid]?.takeIf { it.there == null }
            val now = values()[mbid] ?: 0
            if (had != null && !had.undone(now)) {
                note(mbid, had.copy(there = value))
                queue.flush()
            } else {
                if (had != null) giveBack(mbid, had, now)
                save(mbid, value)
            }
            read += mbid
        }

        // false when it couldn't be told, for which [ask] answers null
        suspend fun refresh(mbid: String, ask: suspend () -> Int?): Boolean {
            // one more try for what a refused login left waiting
            queue.flush()
            val question = Any()
            synchronized(this) { if (queue.waiting(mbid) == null || unread(mbid)) { asked[mbid] = asked[mbid].orEmpty() + question; read -= mbid } }
            var value: Int? = null
            // also for whoever stops waiting, or it would count as on its way for good
            try { value = ask() } finally {
                synchronized(this) {
                    val now = idOf(mbid)
                    val open = asked[now].orEmpty()
                    if (question in open) {
                        // the first answer is enough for all of them
                        asked[now] = if (value == null) open - question else emptySet()
                        if (value != null && value in range) learn(now, value)
                    }
                }
            }
            return value != null
        }

        // [name] is null when signed out, and empty for a login that didn't tell whose it is
        fun follow(name: String?) {
            synchronized(this) {
                val leaves = if (name == null) seen else name != "" && !samePerson(name, owner())
                if (leaves) {
                    // nobody rates until the disk knows about it
                    account.value = null
                    turn++
                    queue.clear()
                    asked.clear()
                    read.clear()
                    turnedDown.clear()
                    // a backup without a name can be anybody's
                    if (owner() != null) forget()
                }
                if (!name.isNullOrEmpty()) belongTo(name)
                // a start without an account may only mean that the sign-ins can't be read, so it hides the ratings and deletes nothing
                seen = name != null
            }
            saved.flushNow()
            account.value = name?.ifEmpty { null }
            queue.loginChanged()
        }
    }

    private companion object {
        const val STARS_AT_ONCE = 50
        const val NAME_MS = 60_000L
        const val LINGER_MS = 2_000L
        const val AGAIN_MS = 15_000L
        const val AGAIN_AT_MOST_MS = 300_000L

        // ignoring the case would also take a dotless i for the other one
        fun samePerson(one: String?, other: String?) = one?.lowercase() == other?.lowercase()
    }
}
