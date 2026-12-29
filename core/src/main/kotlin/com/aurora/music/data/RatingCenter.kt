package com.aurora.music.data

import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MusicBrainzRatings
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
) : SongRatings {
    // public for the backup; never ahead of the queues on disk, or a killed app shows a rating that is never sent
    val saved: Ratings = Ratings(dir) { file, bytes ->
        if (!flushQueues()) throw IOException("What waits could not be saved")
        persistBackupFileAtomically(file, bytes)
    }
    private val stars: Service = Service(File(dir, "musicbrainz_stars.json"), STARS_AT_ONCE, 0, 0..5, { sending }, { saved.saved.value.musicBrainz }, saved::setStars, saved::starsBelongTo, saved::forgetStars) { owner, items ->
        musicBrainz(LoginOf(owner)).send(items)
    }
    private val feelings: Service = Service(File(dir, "listenbrainz_feelings.json"), 1, feelingPauseMs, -1..1, { true }, { saved.saved.value.listenBrainz }, saved::setFeeling, saved::feelingsBelongTo, saved::forgetFeelings) { owner, items ->
        val account = listener
        if (!samePerson(account.username, owner)) SubmitResult.UNAUTHORIZED else items.single().let { listenBrainz.feedback(account.token, it.mbid, it.value) }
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
        kept(subject)?.let { if (it.mbid == NONE) RatingMatch.Missing else RatingMatch.Found(it) } ?: unsure[subject]

    private fun kept(subject: RatingSubject): RatingTarget? = subject.own.firstNotNullOfOrNull(saved::match) ?: when {
        // another one can have the same names, and a lookup tells which it is
        subject.ofSong -> null
        subject.id.isNotEmpty() -> saved.match("${subject.loose}|${subject.id}") ?: if (subject.kind == RatingKind.ALBUM) listed(subject) else null
        subject.itemId.isNotEmpty() -> kept(subject.byName)
        // the rest was filed before the key told versions apart, so without an id it only counts when its own names tell the same version
        else -> saved.match(subject.loose)?.takeIf { versionKey(it.kind, it.title, it.artist) == subject.version }
    }

    // found under other names or from another source, but musicbrainz lists it with this release group or release
    private fun listed(album: RatingSubject) = saved.saved.value.matches.values.firstOrNull {
        it.kind == RatingKind.ALBUM && (it.mbid.equals(album.mbid.trim(), ignoreCase = true) || album.partId.trim().lowercase() in it.releases)
    }

    // goes on for a moment when the menu that asked is closed, so the sheet it opened gets the same answer
    override suspend fun find(subject: RatingSubject): RatingMatch {
        val lookup = synchronized(lookups) {
            answer(subject)?.let { return it }
            (lookups[subject]?.takeIf { it.match.isActive } ?: Lookup(scope.async { keep(subject, lookUp(subject)) }).also { lookups[subject] = it }).also { it.waiting++ }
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

    // what was picked meanwhile wins
    private fun keep(subject: RatingSubject, match: RatingMatch): RatingMatch = synchronized(lookups) {
        answer(subject)?.let { return it }
        when (match) {
            is RatingMatch.Found -> file(subject.own + pages(subject, match.target, offered = true).flatMap(::free), match.target)
            RatingMatch.Unreachable -> Unit
            else -> unsure[subject] = match
        }
        match
    }

    override suspend fun search(kind: RatingKind, text: String): List<RatingTarget>? = searchFor(kind, text)

    override suspend fun versions(subject: RatingSubject): List<RatingTarget>? = when (val match = unsure[subject] ?: lookUp(subject)) {
        is RatingMatch.Unclear -> match.options.also { unsure[subject] = match }
        RatingMatch.Unreachable -> null
        else -> emptyList()
    }

    override fun choose(subject: RatingSubject, target: RatingTarget) = synchronized(lookups) {
        val before = known(subject)
        val pages = pages(subject, target, offered = target in (unsure[subject] as? RatingMatch.Unclear)?.options.orEmpty())
        val sources = pages.flatMap { listOf(it.names, it.loose) }.toSet()
        // sources that had the same match follow
        val same = saved.saved.value.matches.filter { (key, match) -> match.mbid == before?.mbid && (key in sources || key.substringBeforeLast('|') in sources) }.keys
        file(subject.own + same + if (subject.ofSong) pages.flatMap(::free) else listOf(subject.names), target)
    }

    // the pages a match is for; an artist in another script is still the one of the song where the lookup [offered] it
    private fun pages(subject: RatingSubject, target: RatingTarget, offered: Boolean): List<RatingSubject> = when {
        !subject.ofSong -> listOf(subject)
        target.mbid == NONE -> emptyList()
        else -> listOfNotNull(subject.copy(artist = target.artist.ifBlank { subject.artist }), subject.takeIf { offered && !byMany(target.artist) && !artistsMatch(target.artist, it.artist) })
    }

    // where a page has no match of its own yet
    private fun free(page: RatingSubject) = listOfNotNull(page.item?.takeIf { saved.match(it) == null }, page.names.takeIf { kept(page.byName) == null })

    // a well-known album has more than a hundred releases, and one place for them is enough
    private fun file(keys: Collection<String>, target: RatingTarget) =
        keys.distinct().forEachIndexed { i, key -> saved.setMatch(key, if (i == 0) target else target.copy(releases = emptySet())) }

    override fun chooseNone(subject: RatingSubject) = choose(subject, RatingTarget(subject.kind, NONE, subject.title, subject.artist, subject.album))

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
        val asker = stars.owner()
        stars.refresh(mbid) {
            musicBrainz(LoginOf(asker)).read(target.copy(mbid = mbid))?.also { read ->
                if (read.mbid != mbid) {
                    // what listenbrainz says about the old id moves too
                    val told = feeling.await()
                    val listener = feelings.account.value.takeIf { song }
                    move(target.kind, mbid, read.mbid, listener, listener?.takeIf { told }?.let { listenBrainz.feedbackOf(it, read.mbid) })
                }
                // somebody else can be here by now
                synchronized(stars) { saved.setCommunity(idOf(mbid), read.community?.copy(mine = read.mine.takeIf { samePerson(stars.owner(), asker) })) }
            }?.mine
        }
    }

    private fun idOf(mbid: String) = merged[mbid] ?: mbid

    // musicbrainz put [from] together with [to]; all at once, as the sheet can close at any moment. [there] is what [listener] has for the new id on listenbrainz, null when it can't tell
    private fun move(kind: RatingKind, from: String, to: String, listener: String?, there: Int?): Unit = synchronized(stars) { synchronized(feelings) {
        if (idOf(from) == to) return
        val feeling = saved.saved.value.feelings[from]
        val waits = feelings.queue.waiting(from) != null
        val kept = there.takeIf { feelings.account.value == listener }
        // a love or hate that listenbrainz can't tell now would be lost, so the old id stays until it can; one that still waits is newer anyway
        if (kept == null && !waits && (listener != null || (feeling ?: 0) != 0)) return
        val given = feeling != null && (feeling != 0 || waits)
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
        if (given) feelings.put(kind, from, 0)
    } }

    override fun rate(target: RatingTarget, stars: Int) = this.stars.give(target, stars)

    override fun feel(target: RatingTarget, feeling: Int) {
        if (target.kind == RatingKind.SONG) feelings.give(target, feeling)
    }

    // for a connection that is back
    fun flush() {
        stars.queue.flush()
        feelings.queue.flush()
    }

    // for a new musicbrainz sign-in, as one by the same person can look like no change at all
    fun signedIn() = stars.queue.loginChanged()

    fun listenerSignedIn() = feelings.queue.loginChanged()

    // for an app that is about to close
    fun flushNow(): Boolean = listOf(saved.flushNow(), flushQueues()).all { it }

    private fun flushQueues() = listOf(stars.queue.flushNow(), feelings.queue.flushNow()).all { it }

    // "÷" and "×" leave nothing in the key that tells them apart
    private val RatingSubject.loose: String get() = if (recordingKey(title).isBlank()) "$key|${title.trim().lowercase()}" else key

    private val RatingSubject.version: String get() = versionKey(kind, title, artist)

    private val RatingSubject.names: String get() = "$loose|$version"

    // known by its names only
    private val RatingSubject.byName: RatingSubject get() = copy(mbid = "", partId = "", itemId = "", ofSong = false)

    private val RatingSubject.id: String get() = mbid.ifBlank { partId }.trim().lowercase()

    private val RatingSubject.item: String? get() = if (itemId.isEmpty()) null else "$names|${stripMergeNamespace(itemId)}"

    // an album can have several songs called "intro", which only their ids tell apart
    private val RatingSubject.own: List<String> get() = listOfNotNull(if (id.isEmpty()) null else "$names|$id", item).ifEmpty { listOf(if (ofSong) "$names|song" else names) }

    // no token when somebody else signed in meanwhile, so ratings can't end up on their profile
    private inner class LoginOf(private val owner: String?) : MusicBrainzLogin by login {
        override suspend fun token(): String? = login.token()?.takeIf { samePerson(login.name.first(), owner) }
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
        private val save: (String, Int) -> Unit,
        private val belongTo: (String) -> Unit,
        private val forget: () -> Unit,
        private val send: suspend (String?, List<PendingRating>) -> SubmitResult,
    ) {
        // null while not connected; until the settings are read it is whoever was signed in last
        val account = MutableStateFlow(owner())
        // somebody is signed in, so an empty account after this is a sign-out
        @Volatile private var seen = false
        val queue = RatingQueue(scope, file, ready = { seen && wanted() && account.value != null && samePerson(account.value, owner()) }, batch = batch, send = ::deliver)
        // the newest question for each song or album, gone once its answer would be out of date
        private val asked = HashMap<String, Any>()
        // by mbid, until another one is given; it only changes together with what waits
        val turnedDown: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile private var sentAt = System.nanoTime() - pauseMs * 1_000_000

        private suspend fun deliver(items: List<PendingRating>): SubmitResult {
            delay(pauseMs - (System.nanoTime() - sentAt) / 1_000_000)
            // one was replaced or somebody else signed in; leaving it out would count it as sent once it goes back to this value
            val owner = synchronized(this) { if (items.all { it == queue.waiting(it.mbid) }) owner() else return SubmitResult.RETRY }
            saved.flushNow()
            val fit = items.filter { it.value in range }
            sentAt = System.nanoTime()
            val result = if (fit.isEmpty()) SubmitResult.SENT else send(owner, fit)
            if (result == SubmitResult.REJECTED && items.size == 1) {
                // it isn't on the profile and never will be
                synchronized(this) { items.single().let { if (it == queue.waiting(it.mbid)) { save(it.mbid, 0); turnedDown += it.mbid } } }
                saved.flushNow()
            }
            return result
        }

        // the app can have been killed before the newest ones were saved with the others
        fun showWaiting() = queue.pending.value.values.forEach { if (owner() != null && it.value in range) save(it.mbid, it.value) }

        fun give(target: RatingTarget, value: Int) = synchronized(this) {
            if (value in range && account.value != null) put(target.kind, idOf(target.mbid), value)
        }

        // callers hold the lock
        fun put(kind: RatingKind, mbid: String, value: Int) {
            asked -= mbid
            turnedDown -= mbid
            queue.put(PendingRating(kind, mbid, value))
            save(mbid, value)
        }

        // callers hold the lock
        fun move(from: String, to: String) {
            queue.move(from, to)
            showWaiting()
            asked.remove(from)?.let { if (queue.waiting(to) == null) asked[to] = it }
        }

        // false when it couldn't be told, for which [ask] answers null
        suspend fun refresh(mbid: String, ask: suspend () -> Int?): Boolean {
            // one more try for what a refused login left waiting
            queue.flush()
            val question = Any()
            synchronized(this) { if (queue.waiting(mbid) == null) asked[mbid] = question }
            val value = ask()
            synchronized(this) {
                val now = idOf(mbid)
                if (asked[now] === question) {
                    asked -= now
                    if (value != null && value in range) save(now, value)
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
                    queue.clear()
                    asked.clear()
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
        // in place of an id
        const val NONE = "none"

        // ignoring the case would also take a dotless i for the other one
        fun samePerson(one: String?, other: String?) = one?.lowercase() == other?.lowercase()
    }
}
