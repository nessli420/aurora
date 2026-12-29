package com.aurora.music.data

import com.aurora.music.data.remote.YouTubeLookup
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

// a recording or a release group on musicbrainz
enum class RatingKind { SONG, ALBUM }

// a song or album as aurora knows it; for an album [title] is its name and [album] stays empty
data class RatingSubject(
    val kind: RatingKind,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Int = 0,
    val mbid: String = "",
    val videoId: String = "",
    // an album that only a song of [artist] names, so it can also be one by several artists
    val ofSong: Boolean = false,
    // a track of the song or a release of the album, which musicbrainz can only search for
    val partId: String = "",
    // the song or album on its server, which not every list has the musicbrainz ids of
    val itemId: String = "",
) {
    // without the source, so the same song from another account shares its match
    val key: String get() = listOf(kind.name.lowercase(), artistKey(leadCredit(artist)), recordingKey(title), recordingKey(album)).joinToString("|")
}

private const val YOUTUBE_VIDEO = "aurora-yt://video/"

private val YOUTUBE_MUSIC = Session("", "", "", "", ServerType.YOUTUBE_MUSIC).typeLabel

// a download has the address of its file, but still the id of its video
private fun Song.videoId(): String {
    if (streamUrl.startsWith(YOUTUBE_VIDEO)) return streamUrl.removePrefix(YOUTUBE_VIDEO).substringBefore('?')
    val source = playbackSource?.takeIf { it.providerLabel.orEmpty().startsWith(YOUTUBE_MUSIC) } ?: return ""
    return stripMergeNamespace(source.songId ?: id).takeIf(YouTubeLookup.VIDEO_ID::matches).orEmpty()
}

fun Song.ratingSubject() = RatingSubject(RatingKind.SONG, title, artist, album, durationSec, mbid, videoId(), partId = trackMbid, itemId = id)

// null for a song without an album
fun Song.albumSubject(): RatingSubject? = if (album.isBlank()) null else RatingSubject(RatingKind.ALBUM, album, artist, ofSong = true, itemId = albumId)

fun Album.ratingSubject() = RatingSubject(RatingKind.ALBUM, title, artist, mbid = mbid, partId = releaseMbid, itemId = id)

// what gets rated on musicbrainz; [note] tells versions apart, such as "live" or "remix"
data class RatingTarget(
    val kind: RatingKind,
    val mbid: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val year: Int = 0,
    val lengthSec: Int = 0,
    val note: String = "",
    // of an album, as some servers only name one of them
    val releases: Set<String> = emptySet(),
)

sealed interface RatingMatch {
    data class Found(val target: RatingTarget) : RatingMatch
    // best guess first
    data class Unclear(val options: List<RatingTarget>) : RatingMatch
    data object Missing : RatingMatch
    // offline or busy, which says nothing about the song
    data object Unreachable : RatingMatch
}

// [value] is 0 to 5 stars for musicbrainz, and 1 love, -1 hate, 0 neither for listenbrainz
data class PendingRating(val kind: RatingKind, val mbid: String, val value: Int)

// [average] is in stars; [mine] is the listener's own rating in it, null when that isn't known
data class CommunityRating(val average: Float, val votes: Int, val mine: Int? = null) {
    // as it is once [stars] has arrived, since the website is only asked when a sheet opens; null when nobody else rated it
    fun with(stars: Int): CommunityRating? {
        if (mine == null || mine == stars) return copy(mine = null)
        val others = if (mine > 0) votes - 1 else votes
        val all = if (stars > 0) others + 1 else others
        return if (all < 1) null else CommunityRating(((average * votes - mine + stars) / all).coerceIn(0f, 5f), all)
    }
}

data class RatingState(
    val stars: Int = 0,
    val feeling: Int = 0,
    val starsWaiting: Boolean = false,
    val feelingWaiting: Boolean = false,
    val community: CommunityRating? = null,
    // the service didn't take the last one given here and never will
    val starsTurnedDown: Boolean = false,
    val feelingTurnedDown: Boolean = false,
)

// a name is null while that service isn't connected
data class RatingAccounts(
    val musicBrainz: String? = null,
    val listenBrainz: String? = null,
    val musicBrainzRefused: Boolean = false,
    val listenBrainzRefused: Boolean = false,
) {
    val any: Boolean get() = musicBrainz != null || listenBrainz != null
}

// all the screens need; the network, the queue and the files stay behind it
interface SongRatings {
    val accounts: StateFlow<RatingAccounts>

    // only what was matched before, never asks the network
    fun known(subject: RatingSubject): RatingTarget?
    // it isn't there or none was right, as far as that is known without the network
    fun isMissing(subject: RatingSubject): Boolean
    suspend fun find(subject: RatingSubject): RatingMatch

    // null when musicbrainz can't be asked
    suspend fun search(kind: RatingKind, text: String): List<RatingTarget>?
    // the versions it couldn't tell apart by itself, also after one was chosen; empty when there were none, null when musicbrainz can't be asked
    suspend fun versions(subject: RatingSubject): List<RatingTarget>? = emptyList()
    fun choose(subject: RatingSubject, target: RatingTarget)
    // none of the ones it was asked about; [find] then says missing until one is chosen
    fun chooseNone(subject: RatingSubject)

    fun state(target: RatingTarget): Flow<RatingState>
    // reads what the website has now, unless something still waits to be sent
    suspend fun refresh(target: RatingTarget)
    fun rate(target: RatingTarget, stars: Int)
    fun feel(target: RatingTarget, feeling: Int)

    // the rating sheet opens or closes; while it is open, nothing goes out over a rating of the website that isn't read yet
    fun sheet(open: Boolean) = Unit
    // the open sheet had the wrong version, so what was given to [from] goes to [to] and [from] gets back what it had
    fun correct(from: RatingTarget, to: RatingTarget?) = Unit
}

enum class MusicBrainzSignIn { DONE, REFUSED, WRONG_KEY, PORT_TAKEN, TIMED_OUT, OFFLINE }

// the login behind the stars, so a sign-in server could take the place of the own key later
interface MusicBrainzLogin {
    // null while signed out
    val name: Flow<String?>
    val refused: StateFlow<Boolean>

    // [open] shows the page in the browser
    suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit): MusicBrainzSignIn
    suspend fun signOut()

    // one that still works, renewed when needed; null when signed out or refused, throws IOException when offline
    suspend fun token(): String?
    // musicbrainz turned [token] away before its time
    suspend fun tokenRefused(token: String)
}
