package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalRadioTest {
    @get:Rule val temp = TemporaryFolder()

    private fun track(id: String, artist: String, genre: String = "") =
        Song(id, id, artist, "", "", 180, artistId = artist, genre = genre)

    private fun backend(tracks: List<Song>): LocalBackend {
        val catalog = object : LocalCatalog by NoDeviceFiles {
            override val songs = tracks
            override fun song(id: String) = songs.find { it.id == id }
            override fun songsByArtistId(artistId: String) = songs.filter { it.artistId == artistId }
        }
        return LocalBackend(catalog, LocalStore(temp.root), Session("local", "Me", "", "local", ServerType.LOCAL))
    }

    @Test fun aProlificSeedArtistLeavesRoomForOtherArtistsWithRelatedGenreTags() = runBlocking {
        val seed = track("seed", "Dawn", "Disco; House")
        val own = (1..60).map { track("own-$it", seed.artist, "House") }
        val unrelated = (1..60).map { track("unrelated-$it", "Country Band $it", "Country") }
        val related = (1..40).map { track("related-$it", "Other Artist $it", "HOUSE") }
        val radio = backend(listOf(seed) + own + unrelated + related).radio(seed.id)

        assertEquals(40, radio.size)
        assertFalse(seed in radio)
        assertEquals(radio.size, radio.distinctBy { it.id }.size)
        val retained = radio.count { it.artist == seed.artist }
        assertTrue("Expected at most 8 of the 40 slots to repeat the seed artist, got $retained", retained in 1..8)
        assertTrue(radio.all { it in own || it in related })
    }

    @Test fun sparseAndSingleArtistLibrariesFillFromEveryAvailableTrack() = runBlocking {
        val seed = track("seed", "Dawn")
        val own = (1..50).map { track("own-$it", seed.artist) }
        val small = listOf(own.first(), track("other", "Transit"))

        assertEquals(40, backend(listOf(seed) + own).radio(seed.id).distinctBy { it.id }.size)
        assertEquals(small.toSet(), backend(small + seed).radio(seed.id).toSet())
    }

    @Test fun aFullyPlayedGenreCanContinueWithAnotherFileInTheSameMergedSource() = runBlocking {
        val seed = track("seed", "Dawn", "House")
        val finished = (1..60).map { track("own-$it", seed.artist, "House") } +
            (1..45).map { track("played-$it", "DJ $it", "House") }
        val hidden = track("hidden", "Another Artist", "Blues")
        val available = track("new", "Another Artist", "Disco")
        val source = backend(finished + seed + hidden + available)
        val merged = MergedBackend(listOf(source), source.session)
        val repository = MusicRepository({ merged }, DownloadManager(temp.root, { "file://$it" }, { null }))
        val prefix = mergeNamespace(source.session) + MERGE_NAMESPACE_SEP
        val queue = (finished + seed).map { it.copy(id = prefix + it.id) }
        val picks = Autoplay.next(listOf(queue.last()), queue, radio = { repository.radio(it.id) },
            libraryFallback = repository::autoplayAlternatives, hides = { it.id == prefix + hidden.id })
        assertEquals(listOf(prefix + available.id), picks.map { it.id })
    }
}
