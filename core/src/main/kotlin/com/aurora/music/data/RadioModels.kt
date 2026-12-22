package com.aurora.music.data

import com.aurora.music.data.settings.CollectionSettings
import com.aurora.music.model.Song
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest

val radioGenreLabels = listOf(
    "Pop", "Rock", "Jazz", "Classical", "News", "Electronic", "Hip Hop",
    "Country", "Metal", "Ambient", "Lounge", "Dance", "Reggae", "Blues", "Talk",
)

// durationSec 0 marks non-seekable live stream
fun RadioStation.toSong(): Song = Song(
    id = "radio:$uuid",
    title = displayName,
    artist = genre,
    album = "Internet Radio",
    artworkUrl = faviconUrl.orEmpty(),
    durationSec = 0,
    // older versions saved a station as typed, often without its http://
    streamUrl = streamUrl.orEmpty().let { radioStreamUrl(it) ?: it },
    accentArgb = accentArgbFor("radio:$uuid"),
)

fun Song.isRadio(): Boolean = id.startsWith("radio:")

internal fun String.isRadioBrowserStationId(): Boolean = isNotBlank() && !startsWith("custom:") && !startsWith("subsonic:")

@OptIn(ExperimentalCoroutinesApi::class)
fun MusicRepository.observeInternetRadioStations(
    ready: Flow<Boolean?>, accountEpoch: Flow<Int>, libraryReload: Flow<Int>, offline: Flow<Boolean>,
): Flow<List<RadioStation>> = combine(ready, accountEpoch, libraryReload, offline) { sessionReady, _, _, isOffline ->
    sessionReady == true && !isOffline
}.transformLatest { online ->
    emit(emptyList())
    if (online) emit(internetRadioStations())
}

// what a playing station's heart saves
fun Song.toStation(): RadioStation = id.removePrefix("radio:").let { uuid ->
    RadioStation(uuid = uuid, name = title, streamUrl = streamUrl, faviconUrl = artworkUrl, tags = artist, custom = uuid.startsWith("custom:"))
}

// the player heart used to file stations among the local library's song likes, where no list showed them
suspend fun moveStationLikes(store: LocalStore, settings: CollectionSettings, lookup: suspend (List<String>) -> List<RadioStation>?) {
    val old = store.likedIds().filter { it.startsWith("radio:") }.map { it.removePrefix("radio:") }
    if (old.isEmpty()) return
    val kept = settings.radioFavorites.first().mapTo(HashSet()) { it.uuid }
    val missing = old.filter { it !in kept && it.isRadioBrowserStationId() }
    val found = (if (missing.isEmpty()) null else lookup(missing)).orEmpty().filter { it.uuid in missing }.distinctBy { it.uuid }
    found.forEach { settings.saveRadioStation(it) }
    // a station only leaves the likes once it is really saved
    val moved = settings.radioFavorites.first().mapTo(HashSet()) { it.uuid }
    old.filter { it in moved }.forEach { store.setLiked("radio:$it", false) }
}
