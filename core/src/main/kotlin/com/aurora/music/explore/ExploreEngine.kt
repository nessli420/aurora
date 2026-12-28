package com.aurora.music.explore

import com.aurora.music.ai.DjCandidate
import com.aurora.music.ai.DjIntent
import com.aurora.music.ai.DjPicker
import com.aurora.music.ai.djPrimaryArtist
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.isImportedSongId
import com.aurora.music.data.qualifiesAsPlay
import com.aurora.music.foryou.MixBuilder
import com.aurora.music.foryou.MixClock
import com.aurora.music.foryou.MixTaste
import com.aurora.music.foryou.creditNames
import com.aurora.music.foryou.mixArtistKey
import com.aurora.music.foryou.mixTrackKey
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/** An artist you play, where the map starts. [love] is 1 for the one you play most. */
class Anchor(val key: String, val name: String, val love: Double, val plays: Int, val songs: List<Song>)

/** What one source plays next to an anchor. [trust] is how much its idea of similar says. */
class Echo(val anchor: String, val source: String, val trust: Double, val songs: List<Song>)

/** An album as the history knows it. */
class HeardAlbum(val id: String, val title: String, val artist: String, val artworkUrl: String, val songs: Set<String>, val last: Long)

/** Works out what the page shows. Everything here only computes; [Explore] asks the sources. */
object ExploreEngine {
    const val ANCHORS = 10
    private const val STEADY = 5
    private const val KNOWN_PLAYS = 3
    private const val SONGS_EACH = 4
    private const val NEIGHBOURS = 40
    private const val RANK_HALF = 8.0
    private const val STARTED_MIN = 5
    private const val STARTED_SHARE = 0.75
    private const val VARIOUS = "various artists"
    private val NOBODY = setOf("", "unknown artist", "unknown", VARIOUS, "various", "va", "soundtrack", "original cast")
    private val FLOW = DjIntent(energyStart = 0, energyEnd = 10)

    fun artistKey(credit: String): String = mixArtistKey(credit)
    fun trackKey(song: Song): String = mixTrackKey(song)
    fun albumKey(artist: String, title: String): String = mixArtistKey(artist) + "|" + ALBUM_EXTRA.replace(title.lowercase(), "").trim()
    private val ALBUM_EXTRA = Regex("\\s*[(\\[][^)\\]]*(?:deluxe|remaster|edition|version|expanded|anniversary|bonus)[^)\\]]*[)\\]]")

    // sets, episodes, previews and chapters are no songs to get to know someone by
    fun isSong(song: Song): Boolean = song.id.isNotEmpty() && song.title.isNotBlank() && artistKey(song.artist) !in NOBODY && DjPicker.score(FLOW, DjCandidate(song)) != null

    /** Who a credit names first. */
    fun leadOf(credit: String): String = djPrimaryArtist(credit)

    private val REWORKED = Regex("[(\\[|–-][^()\\[\\]]*\\b(?:slowed|sped[ -]?up|speed up|nightcore|8d audio|karaoke|tik ?tok|bass boosted|1 hour|originally performed by|made famous by)\\b", RegexOption.IGNORE_CASE)

    private val UPLOAD = Regex("\\b(?:official|lyrics?|audio|video|visuali[sz]er)\\b", RegexOption.IGNORE_CASE)

    // "Somebody - Song (lyrics)" on another name's channel
    private fun isMisfiled(song: Song): Boolean {
        val said = song.title.substringBefore(" - ", "")
        return said.isNotBlank() && UPLOAD.containsMatchIn(song.title) && !creditNames(song.artist, artistKey(said))
    }

    // an upload that only changed the speed of somebody's song introduces nobody, nor does one that credits the wrong artist
    internal fun introduces(song: Song, hidden: (Song) -> Boolean = { false }) = isSong(song) && !REWORKED.containsMatchIn(song.title) && !isMisfiled(song) && !hidden(song)

    // the page of a song they share with others can be that of any of them
    private fun pageOf(name: String, songs: Collection<Song>) =
        songs.firstOrNull { it.artistId.isNotBlank() && !isImportedSongId(it.id) && it.artist.trim().equals(name, ignoreCase = true) }?.artistId.orEmpty()

    /** What the plays say. Without any, [liked] songs stand in for them. */
    class Taste internal constructor(events: List<PlayEvent>, val clock: MixClock, skips: Map<String, Int> = emptyMap(), liked: List<Song> = emptyList()) {
        private val taste = MixTaste(events, clock, skips)
        val basis: ExploreBasis
        val plays: Int
        private val names = HashMap<String, String>()
        private val playsOf = HashMap<String, Int>()
        private val love = HashMap<String, Double>()
        private val songs = HashMap<String, LinkedHashMap<String, Song>>()
        // one play or a skip is enough to have heard it
        private val heard = HashSet<String>()
        val albums: List<HeardAlbum>

        init {
            class Shelf(val event: PlayEvent) { val songs = HashSet<String>(); var last = event.timestamp }
            val shelves = LinkedHashMap<String, Shelf>()
            var counted = 0
            for (e in events) {
                // gson leaves nulls in old rows
                val id = (e.songId as String?).orEmpty()
                val title = (e.title as String?).orEmpty()
                val credit = (e.artist as String?).orEmpty()
                if (id.isEmpty() || title.isBlank() || id.startsWith("radio:") || id.startsWith("podcast:")) continue
                val song = Song(id, title, credit, (e.album as String?).orEmpty(), (e.artworkUrl as String?).orEmpty(), e.durationSec,
                    albumId = (e.albumId as String?).orEmpty(), artistId = (e.artistId as String?).orEmpty())
                val key = trackKey(song)
                heard += key
                if (!e.qualifiesAsPlay || !isSong(song)) continue
                counted++
                val artist = artistKey(credit)
                names.putIfAbsent(artist, djPrimaryArtist(credit))
                playsOf.merge(artist, 1, Int::plus)
                val own = songs.getOrPut(artist) { LinkedHashMap() }
                // an imported play has no id a source could answer to
                if (own[key]?.let { isImportedSongId(it.id) } != false) own[key] = song
                if (song.album.isNotBlank() && !isImportedSongId(id)) {
                    val shelf = shelves.getOrPut(albumKey(credit, song.album)) { Shelf(e) }
                    shelf.songs += key
                    shelf.last = maxOf(shelf.last, e.timestamp)
                }
            }
            albums = shelves.values.map { HeardAlbum(it.event.albumId, it.event.album, it.event.artist, it.event.artworkUrl, it.songs, it.last) }
            love += taste.artistLove.filterKeys { it in names }
            plays = counted
            if (love.isEmpty()) for (song in liked.filter(::isSong)) {
                val artist = artistKey(song.artist)
                names.putIfAbsent(artist, djPrimaryArtist(song.artist))
                love.merge(artist, 1.0, Double::plus)
                songs.getOrPut(artist) { LinkedHashMap() }.putIfAbsent(trackKey(song), song)
                heard += trackKey(song)
            }
            basis = when { counted > 0 && love.isNotEmpty() -> ExploreBasis.PLAYS; love.isNotEmpty() -> ExploreBasis.LIKES; else -> ExploreBasis.NOTHING }
        }

        fun hasHeard(song: Song) = trackKey(song) in heard
        private val heardAlbums by lazy { albums.mapTo(HashSet()) { albumKey(it.artist, it.title) } }
        fun hasHeardAlbum(artist: String, title: String) = albumKey(artist, title) in heardAlbums
        fun playsOf(artist: String): Int = playsOf[artist] ?: 0
        fun knows(artist: String): Boolean = (playsOf[artist] ?: 0) >= KNOWN_PLAYS || basis == ExploreBasis.LIKES && artist in love

        /**
         * The artists to start from: the few you play most always, and of the ones behind them others every day and with every
         * [round], so the map moves on while it stays yours.
         */
        fun anchors(round: Int = 0, count: Int = ANCHORS, dismissed: Set<String> = emptySet()): List<Anchor> {
            val ranked = love.entries.filter { it.key !in dismissed && songs[it.key] != null }
                .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).map { it.key }
                .take(STEADY + (count - STEADY).coerceAtLeast(0) * 4)
                // a duet of somebody who is there on their own already would put them on the map twice
                .let { all -> all.filterIndexed { i, key -> all.subList(0, i).none { creditNames(names.getValue(key), it) } } }
            val top = ranked.firstOrNull()?.let { love.getValue(it) } ?: return emptyList()
            val steady = ranked.take(STEADY)
            val behind = ranked.drop(STEADY)
            val random = Random(clock.day * 31 + round)
            // a draw weighted by how much each is played
            val drawn = behind.sortedByDescending { ln(random.nextDouble().coerceAtLeast(1e-9)) / love.getValue(it).coerceAtLeast(1e-6) }.take((count - STEADY).coerceAtLeast(0))
            return (steady + drawn).map { key ->
                val own = songs.getValue(key).entries.sortedByDescending { taste.affinity[it.key] ?: 0.0 }.map { it.value }
                Anchor(key, names.getValue(key), love.getValue(key) / top, playsOf(key), own)
            }
        }
    }

    /** What an artist's own page on a catalogue told. */
    class ArtistPage(val artistId: String, val art: String, val songs: List<Song>, val albums: List<Album>)

    /** The anchors as the map's middle. */
    fun home(anchors: List<Anchor>, pages: Map<String, ArtistPage> = emptyMap(), taste: Taste, hidden: (Song) -> Boolean = { false }): List<MapArtist> = anchors.map { a ->
        val page = pages[a.key]
        val known = a.songs.firstOrNull { it.artworkUrl.isNotBlank() }
        MapArtist(a.key, a.name, 0, sqrt(a.love).toFloat(), plays = a.plays, songs = unheard(page?.songs.orEmpty(), taste, hidden).take(SONGS_EACH),
            art = page?.art.orEmpty().ifBlank { known?.artworkUrl.orEmpty() }, artistId = page?.artistId.orEmpty().ifBlank { pageOf(a.name, a.songs) })
    }

    private fun unheard(songs: List<Song>, taste: Taste, hidden: (Song) -> Boolean) =
        songs.filter { introduces(it, hidden) && !taste.hasHeard(it) }.distinctBy(::trackKey)

    /**
     * Who is next to the artists you play. Every source that plays someone near an anchor adds to that artist, more when it does so
     * early, when it is an anchor you love, and when several sources or anchors agree.
     */
    fun neighbours(anchors: List<Anchor>, echoes: List<Echo>, taste: Taste, dismissed: Set<String> = emptySet(), hidden: (Song) -> Boolean = { false }): List<MapArtist> {
        class Found(val name: String) {
            val from = HashMap<String, Double>()
            val songs = LinkedHashMap<String, Song>()
        }
        val love = anchors.associate { it.key to it.love }
        val found = HashMap<String, Found>()
        // two names in one with somebody who is on the map already
        val shared = HashMap<String, Boolean>()
        fun isShared(artist: String, credit: String) = shared.getOrPut(artist) { love.keys.any { creditNames(djPrimaryArtist(credit), it) } }
        for (echo in echoes) {
            val weight = sqrt(love[echo.anchor] ?: continue) * echo.trust
            // an artist counts once per answer, at their first song
            val seen = HashSet<String>()
            echo.songs.filter { introduces(it, hidden) }.forEachIndexed { rank, song ->
                val artist = artistKey(song.artist)
                if (artist in love || artist in dismissed || taste.knows(artist) || isShared(artist, song.artist)) return@forEachIndexed
                val entry = found.getOrPut(artist) { Found(djPrimaryArtist(song.artist)) }
                if (seen.add(artist)) entry.from.merge(echo.anchor, weight / (1 + rank / RANK_HALF), Double::plus)
                if (!taste.hasHeard(song)) entry.songs.putIfAbsent(trackKey(song), song)
            }
        }
        val ranked = found.entries.filter { it.value.songs.isNotEmpty() }
            .map { (key, f) -> Triple(key, f, f.from.values.sum() * sqrt(f.from.size.toDouble())) }
            .sortedWith(compareByDescending<Triple<String, Found, Double>> { it.third }.thenBy { it.first }).take(NEIGHBOURS)
        val top = ranked.firstOrNull()?.third ?: return emptyList()
        // with one or two anchors nobody is next to several, so the closest ones are those the sources agree on most
        val agreed = ranked.count { it.second.from.size >= 2 }
        return ranked.mapIndexed { i, (key, f, score) ->
            val close = if (agreed >= NEAR_MIN) f.from.size >= 2 else i < ranked.size / 3
            MapArtist(key, f.name, if (close) 1 else 2, (score / top).toFloat(), f.from.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).map { it.key },
                taste.playsOf(key), f.songs.values.take(SONGS_EACH), artistId = pageOf(f.name, f.songs.values))
        }
    }
    private const val NEAR_MIN = 3

    /** Where a trail goes from [song]: the first song by someone new, not by anyone near where the trail began. */
    fun nextStep(candidates: List<Song>, walked: Set<String>, near: Set<String>, taste: Taste, dismissed: Set<String> = emptySet(), hidden: (Song) -> Boolean = { false }): Song? {
        val open = candidates.filter { song ->
            val artist = artistKey(song.artist)
            introduces(song, hidden) && artist !in walked && artist !in dismissed && !taste.knows(artist) && !taste.hasHeard(song)
        }
        return open.firstOrNull { artistKey(it.artist) !in near } ?: open.firstOrNull()
    }

    /** The outer ring: whoever plays next to the later steps of the trails. [steps] has the artist of a step and what its radio played. */
    fun outer(steps: List<Pair<Song, List<Song>>>, inside: Set<String>, taste: Taste, dismissed: Set<String> = emptySet(), hidden: (Song) -> Boolean = { false }): List<MapArtist> {
        class Found(val name: String) { val from = LinkedHashSet<String>(); val songs = LinkedHashMap<String, Song>(); var score = 0.0 }
        val found = LinkedHashMap<String, Found>()
        for ((step, songs) in steps) {
            val by = artistKey(step.artist)
            val seen = HashSet<String>()
            songs.filter { introduces(it, hidden) && !taste.hasHeard(it) }.forEachIndexed { rank, song ->
                val artist = artistKey(song.artist)
                if (artist == by || artist in inside || artist in dismissed || taste.knows(artist)) return@forEachIndexed
                val entry = found.getOrPut(artist) { Found(djPrimaryArtist(song.artist)) }
                entry.from += by
                if (seen.add(artist)) entry.score += 1 / (1 + rank / RANK_HALF)
                entry.songs.putIfAbsent(trackKey(song), song)
            }
        }
        val top = found.values.maxOfOrNull { it.score } ?: return emptyList()
        return found.entries.sortedWith(compareByDescending<Map.Entry<String, Found>> { it.value.score }.thenBy { it.key }).take(NEIGHBOURS / 2).map { (key, f) ->
            MapArtist(key, f.name, 3, (f.score / top).toFloat(), f.from.toList(), taste.playsOf(key), f.songs.values.take(SONGS_EACH),
                artistId = pageOf(f.name, f.songs.values))
        }
    }

    /** Songs you haven't heard by everyone on the map, the closest and strongest artists first. */
    fun listens(map: List<MapArtist>, dismissed: Set<String> = emptySet()): List<FirstListen> {
        val names = map.associate { it.key to it.name }
        val taken = HashSet<String>()
        return map.sortedWith(compareBy<MapArtist> { it.ring }.thenByDescending { it.strength }).flatMap { artist ->
            val near = if (artist.ring == 0) listOf(artist.name) else artist.near.mapNotNull { names[it] }.take(2)
            artist.songs.filter { "$SONG_MARK${trackKey(it)}" !in dismissed && taken.add(trackKey(it)) }.take(if (artist.ring == 3) 1 else 2).map { FirstListen(it, artist.ring, near) }
        }
    }

    /** New albums by [anchors], from the pages their catalogues have of them; the newest year first, one or two each. */
    fun releases(anchors: List<Anchor>, pages: Map<String, ArtistPage>, taste: Taste, year: Int, month: Int): List<NewRelease> {
        // what came out in december is still new in january
        val since = if (month <= 2) year - 1 else year
        return anchors.flatMap { a ->
            pages[a.key]?.albums.orEmpty().filter { it.year in since..year + 1 && !taste.hasHeardAlbum(it.artist.ifBlank { a.name }, it.title) }
                .distinctBy { albumKey(a.name, it.title) }.sortedByDescending { it.year }.take(2).map { NewRelease(if (it.artist.isBlank()) it.copy(artist = a.name) else it, a.name, a.plays) }
        }
    }

    /** The albums worth asking about: a few songs played, the latest first. */
    fun openAlbums(taste: Taste, count: Int): List<HeardAlbum> = taste.albums.filter { it.songs.size >= 2 && it.id.isNotBlank() }
        .sortedByDescending { it.last }.take(count)

    /** Null when the album is too short, or as good as heard. */
    fun started(album: HeardAlbum, tracks: List<Song>, taste: Taste, year: Int = 0): StartedAlbum? {
        val songs = tracks.distinctBy(::trackKey)
        val rest = songs.filter { !taste.hasHeard(it) }
        val heard = songs.size - rest.size
        if (songs.size < STARTED_MIN || heard < 1 || heard > songs.size * STARTED_SHARE) return null
        return StartedAlbum(Album(album.id, album.title, album.artist, album.artworkUrl.ifBlank { tracks.firstOrNull()?.artworkUrl.orEmpty() }, year, songs.size), heard, songs.size, rest)
    }

    /** Albums you own and never played, the ones closest to what you do play first; the rest changes every day. */
    fun waiting(library: List<Album>, map: List<MapArtist>, taste: Taste, seed: Long, count: Int): List<Album> {
        val strength = map.associate { it.key to (if (it.ring == 0) 2f else 1f) + it.strength }
        val random = Random(seed)
        val each = HashMap<String, Int>()
        return library.filter { it.id.isNotBlank() && it.title.isNotBlank() && it.playCount == 0 && !taste.hasHeardAlbum(it.artist, it.title) }
            .distinctBy { albumKey(it.artist, it.title) }.shuffled(random).sortedByDescending { strength[artistKey(it.artist)] ?: 0f }
            .filter { each.merge(artistKey(it.artist), 1, Int::plus)!! <= 2 }.take(count)
    }

    /** The genres around you: what your songs and the ones played next to them are tagged with, those of the anchors you love most first. */
    fun genres(anchors: List<Anchor>, own: List<Song>, echoes: List<Echo>, count: Int): List<ExploreGenre> {
        val love = anchors.associate { it.key to it.love }
        val weight = HashMap<String, Double>()
        val spelled = HashMap<String, String>()
        fun add(song: Song, w: Double) = MixBuilder.styles(song.genre).forEach { (key, name) ->
            if (key.length <= 24) { weight.merge(key, w, Double::plus); spelled.putIfAbsent(key, name) }
        }
        own.forEach { add(it, 2.0 * (love[artistKey(it.artist)] ?: 0.25)) }
        echoes.forEach { echo -> echo.songs.take(20).forEach { add(it, (love[echo.anchor] ?: 0.0) * 0.5) } }
        return weight.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).take(count)
            .map { (key, _) -> ExploreGenre(key, spelled.getValue(key).replaceFirstChar(Char::uppercase)) }
    }

    /** The artists of a reach, with whoever leads to them, so no line on the map ends in nothing. */
    fun shown(map: List<MapArtist>, reach: Reach, count: Int): List<MapArtist> {
        if (count <= 0) return emptyList()
        val byKey = map.associateBy { it.key }
        val home = map.filter { it.ring == 0 }.sortedByDescending { it.strength }
        // your own artists hold their place at every distance, fewer of them the further out it goes
        val middle = home.take(when (reach) { Reach.NEAR -> count * 45 / 100; Reach.FURTHER -> count * 35 / 100; Reach.FAR -> count * 20 / 100 }.coerceAtLeast(1))
        val out = LinkedHashMap<String, MapArtist>()
        middle.forEach { out[it.key] = it }
        val rings = map.filter { it.ring in reach.rings && it.ring > 0 }.sortedByDescending { it.strength }.groupBy { it.ring }
        // both rings of a reach get their share, the nearer one first
        val wanted = (0 until (rings.values.maxOfOrNull { it.size } ?: 0)).flatMap { i -> rings.toSortedMap().values.mapNotNull { it.getOrNull(i) } }
        for (artist in wanted) {
            if (artist.key in out) continue
            val path = ArrayList<MapArtist>()
            var at: MapArtist? = artist
            while (at != null && at.key !in out && path.size < 4) {
                path += at
                at = if (at.near.any { it in out }) null else at.near.firstNotNullOfOrNull(byKey::get)
            }
            if (out.size + path.size > count) { if (out.size >= count) break else continue }
            path.asReversed().forEach { out[it.key] = it }
        }
        for (artist in home) if (out.size < count && reach != Reach.FAR) out.putIfAbsent(artist.key, artist)
        return out.values.toList()
    }

    const val SONG_MARK = "song:"
}
