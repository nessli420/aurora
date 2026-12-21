package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaylistSuggestionsTest {
    private fun song(id: String, artist: String = "Artist $id") = Song(id, "Title $id", artist, "Album", "", 180)
    private val playlist = List(8) { song("p$it") }

    // each song leads to a few of its own, some of them shared
    private fun stations(perSeed: Int): suspend (List<Song>, List<Song>) -> List<Song> = { seeds, avoid ->
        Autoplay.next(seeds, avoid, radio = { seed -> List(perSeed) { song("${seed.id}-$it") } + song("shared") }, limit = PlaylistSuggestions.POOL)
    }

    @Test fun refreshingNeverRepeatsWhileThereIsSomethingNew() = runBlocking {
        val suggestions = PlaylistSuggestions(stations(6), random = Random(1))
        val seen = ArrayList<String>()
        repeat(9) { seen += suggestions.next(playlist, 5).also { assertEquals(5, it.size) }.map { it.id } }
        assertEquals(45, seen.toSet().size)
        assertTrue(seen.none { id -> playlist.any { it.id == id } })
    }

    @Test fun itKeepsGoingOnceEverythingWasShown() = runBlocking {
        val suggestions = PlaylistSuggestions(stations(1), random = Random(2))
        // nine songs to find in all
        repeat(12) { round ->
            val songs = suggestions.next(playlist, 5)
            assertTrue("round $round", songs.isNotEmpty())
            assertEquals(songs.size, songs.map { it.id }.toSet().size)
        }
    }

    @Test fun aSongAddedMeanwhileIsNotSuggestedAgain() = runBlocking {
        val suggestions = PlaylistSuggestions({ _, _ -> listOf(song("x"), song("y"), song("z")) }, random = Random(3))
        val first = suggestions.next(playlist, 1).single()
        assertEquals("x", first.id)
        // the same recording under another id
        val grown = playlist + first + song("other-id").copy(title = "Title y", artist = "Artist y")
        assertEquals("z", suggestions.next(grown, 1).single().id)
    }

    @Test fun anEmptyPlaylistFollowsWhatYouPlay() = runBlocking {
        val seeds = mutableListOf<String>()
        val suggestions = PlaylistSuggestions({ from, _ -> seeds += from.map { it.id }; listOf(song("new")) }, starters = { listOf(song("liked")) })
        assertEquals(listOf("new"), suggestions.next(emptyList(), 1).map { it.id })
        assertEquals(listOf("liked"), seeds)
        assertTrue(PlaylistSuggestions({ _, _ -> error("nothing to follow") }).next(emptyList(), 5).isEmpty())
    }

    @Test fun addingPutsAnotherSuggestionInItsPlace() = runBlocking {
        val tracks = playlist.toMutableList()
        var works = true
        val shelf = SuggestionShelf(CoroutineScope(Dispatchers.Unconfined), PlaylistSuggestions(
            { _, avoid -> List(10) { song("n$it") }.filter { it !in avoid } }, random = Random(4)), 3, { tracks }) { works.also { ok -> if (ok) tracks += it } }
        shelf.start()
        assertEquals(listOf("n0", "n1", "n2"), shelf.state.value.songs.map { it.id })
        shelf.add(shelf.state.value.songs[1])
        assertEquals(listOf("n0", "n3", "n2"), shelf.state.value.songs.map { it.id })
        works = false
        var result = true
        shelf.add(shelf.state.value.songs[0]) { result = it }
        assertFalse(result)
        assertEquals(listOf("n0", "n3", "n2"), shelf.state.value.songs.map { it.id })
        assertTrue(shelf.state.value.adding.isEmpty())
        shelf.refresh()
        assertEquals(listOf("n4", "n5", "n6"), shelf.state.value.songs.map { it.id })
    }

    @Test fun aFailureLeavesThePageUsable() = runBlocking {
        val shelf = SuggestionShelf(CoroutineScope(Dispatchers.Unconfined), PlaylistSuggestions({ _, _ -> error("offline") }), 3, { playlist }) { true }
        shelf.start()
        assertEquals(SuggestionsState(), shelf.state.value)
    }
}
