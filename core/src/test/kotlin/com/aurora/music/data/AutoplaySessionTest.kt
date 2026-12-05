package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplaySessionTest {
    private fun track(id: String, artist: String, genre: String = "House", title: String = id) =
        Song(id, title, artist, "", "", 180, genre = genre)

    private val current = track("First Light", "Dawn")
    private val earlier = track("After Dark", "Dusk")
    private val seeds = listOf(current, earlier)

    @Test fun aRecordingThatFitsBothSeedsSurfacesEarlyAcrossSources() = runBlocking {
        val common = track("source-a", "Transit", title = "Crossing")
        val remaster = common.copy(id = "source-b", title = "Crossing (Remastered)")
        val first = listOf(track("Road", "North", "Country"), common, track("Signal", "Relay"))
        val second = listOf(track("Trail", "West", "Bluegrass"), remaster, track("Beacon", "Prism"))

        val picks = Autoplay.next(seeds, seeds, radio = { if (it == current) first else second })
        val versions = setOf(common.id, remaster.id)
        val rank = picks.indexOfFirst { it.id in versions } + 1

        assertTrue("Expected the shared recording in the first two picks, got rank $rank", rank in 1..2)
        assertEquals(1, picks.count { it.id in versions })
        assertTrue("Expected a session genre among the opening picks", picks.take(2).any { it.genre == current.genre })
    }

    @Test fun spacesArtistsAcrossThePlayingTrackAndTheIncomingBatch() = runBlocking {
        val first = listOf(track("Horizon", current.artist), track("Satellite", "Prism"))
        val second = listOf(track("Skyline", current.artist), track("Orbit", "Transit"))

        val picks = Autoplay.next(seeds, seeds, radio = { if (it == current) first else second })
        val artists = listOf(current.artist) + picks.map { it.artist }

        assertEquals(4, picks.size)
        assertEquals("Adjacent repeats in $artists", 0, artists.zipWithNext().count { (a, b) -> a == b })
    }

    @Test fun limitedCatalogStillPlaysAnArtistWhenThereIsNoAlternative() = runBlocking {
        val available = listOf(track("Horizon", current.artist), track("Skyline", current.artist))
        val picks = Autoplay.next(listOf(current), listOf(current), radio = { available })

        assertEquals(available.map { it.id }.toSet(), picks.map { it.id }.toSet())
    }

    @Test fun triesFallbackWhenEveryRadioCandidateIsIneligible() = runBlocking {
        val queued = track("original", "Transit", title = "Crossing")
        val remaster = queued.copy(id = "remaster", title = "Crossing (Remastered)")
        val hidden = track("hidden", "Prism")
        val episode = track("podcast:show", "A Podcast")
        val available = listOf(track("Side Street", "Relay"), track("Cross Town", "Canal"))
        var requests = 0

        val picks = Autoplay.next(listOf(current), listOf(current, queued),
            radio = { listOf(remaster, hidden, episode) },
            fallback = { requests++; available },
            limit = 2,
            hides = { it.id == hidden.id })

        assertEquals("Number of playable fallback tracks", 2, picks.size)
        assertEquals(available.map { it.id }.toSet(), picks.map { it.id }.toSet())
        assertEquals(1, requests)
    }

    @Test fun fullRadioBatchDoesNotRequestFallback() = runBlocking {
        val available = listOf(track("Side Street", "Relay"), track("Cross Town", "Canal"))
        var requests = 0
        val picks = Autoplay.next(listOf(current), listOf(current), radio = { available },
            fallback = { requests++; emptyList() }, limit = 2)

        assertEquals(2, picks.size)
        assertEquals(0, requests)
    }

    @Test fun aPlayablePartialRadioDoesNotWaitForSonicFallback() = runBlocking {
        val ready = track("Side Street", "Relay")
        var requests = 0
        val picks = Autoplay.next(seeds, seeds, radio = { listOf(ready) },
            fallback = { requests++; listOf(track("Backup", "Canal")) }, limit = 3)

        assertEquals(0, requests)
        assertEquals(listOf(ready.id), picks.map { it.id })
    }

    @Test fun emptyRadioTriesFallbackSeedsInOrderUntilThereAreEnoughSongs() = runBlocking {
        val older = track("Midnight", "Solstice")
        val session = listOf(current, earlier, older)
        val ready = listOf(track("Side Street", "Relay"), track("Cross Town", "Canal"))
        val requests = mutableListOf<String>()
        val picks = Autoplay.next(session, session, radio = { emptyList() },
            fallback = { seed ->
                requests += seed.id
                if (seed == earlier) ready else emptyList()
            }, limit = 2)

        assertEquals(listOf(current.id, earlier.id), requests)
        assertEquals(ready.map { it.id }.toSet(), picks.map { it.id }.toSet())
    }

    @Test fun generatedTracksKeepTheLatestListenerSelectionAmongTheSeeds() {
        val generated = (1..15).map { track("Radio $it", "Band $it") }
        val played = listOf(earlier, current) + generated
        val result = Autoplay.seeds(played, count = 3, generatedIds = generated.map { it.id }.toSet())

        assertTrue("Lost the listener's latest selection in $result", current in result)
        assertTrue("Lost the current track in $result", generated.last() in result)
        assertTrue(result.size <= 3)
        assertEquals(result.size, result.distinctBy { it.artist }.size)
    }

    @Test fun sameArtistRadioTrackDoesNotDisplaceTheListenersOriginalSong() {
        val generated = track("Side Street", current.artist)
        val played = listOf(earlier, current, generated)
        val result = Autoplay.seeds(played, count = 3, generatedIds = setOf(generated.id))

        assertTrue(current in result)
        assertEquals(generated.id, result.first().id)
        assertTrue(earlier in result)
    }

    @Test fun acousticMatchLeadsForUntaggedSongsWithoutRepeatedVectorLookups() = runBlocking {
        val seed = current.copy(genre = "")
        val fast = track("Overdrive", "Relay", genre = "")
        val slow = track("Coasting", "Prism", genre = "")
        val available = listOf(fast, slow, fast)
        fun acousticVector(intensity: Float, tempo: Float) = FloatArray(51).apply {
            this[26] = intensity // spectral centroid
            this[29] = intensity // flux
            this[36] = intensity // RMS
            this[50] = tempo
        }
        val quiet = acousticVector(0.1f, 0.2f)
        val energetic = acousticVector(0.9f, 0.8f)
        val vectors = mapOf(seed.id to quiet, slow.id to quiet, fast.id to energetic)
        val lookups = mutableMapOf<String, Int>()

        val picks = Autoplay.next(listOf(seed), listOf(seed), radio = { available }, sonic = { id ->
            lookups[id] = (lookups[id] ?: 0) + 1
            vectors[id]
        })

        assertEquals(slow.id, picks.first().id)
        assertTrue("Expected one lookup per distinct track, got $lookups", lookups.values.all { it == 1 })
    }

    @Test fun aRecentListenMakesRoomForAnEquallyRelevantDiscovery() = runBlocking {
        val familiar = track("Coasting", "Prism")
        val discovery = track("Daybreak", "Transit")
        val available = listOf(familiar, discovery)
        val heard = PlayEvent(familiar.id, familiar.title, familiar.artist, familiar.album,
            familiar.albumId, familiar.artistId, "", familiar.durationSec,
            timestamp = System.currentTimeMillis() - 5 * 60_000L,
            listenedMs = familiar.durationSec * 1_000L, ending = PlayEnding.COMPLETED)

        val baseline = Autoplay.next(listOf(current), listOf(current), radio = { available }, limit = 1)
        val personalized = Autoplay.next(listOf(current), listOf(current), radio = { available },
            limit = 1, history = listOf(heard))

        assertEquals(familiar.id, baseline.single().id)
        assertEquals(discovery.id, personalized.single().id)
    }
}
