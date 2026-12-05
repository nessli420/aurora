package com.aurora.music.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecentLocalSkipsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun play(index: Int, ending: PlayEnding? = PlayEnding.SKIPPED) = DetailedPlay(
        "play-$index", index * 10_000L, index * 10_000L + 3_000, 3_000,
        PlayedTrack("song-$index", "Song $index", "Artist", "", "", "", 200), ending = ending,
    )

    private fun store() = JsonLinesDetailedListeningStore(folder.newFile("insights.jsonl"), "windows")

    @Test fun onlyFinalLocalSkipsContributeAndCorrectionsReplaceTheOriginalPlay() = runBlocking {
        val store = store()
        val first = play(1)
        store.save(first)
        store.save(first)
        store.save(play(2, PlayEnding.STOPPED))
        store.save(play(3, null))
        store.save(play(4, PlayEnding.COMPLETED))
        store.save(play(5).copy(imported = true))
        store.save(play(6))
        store.summary() // drain the writer before reading the synchronous snapshot
        assertEquals(listOf("song-6", "song-1"), store.recentLocalSkips().map { it.songId })

        store.save(first.copy(ending = PlayEnding.COMPLETED))
        store.summary()
        val left = store.recentLocalSkips().single()
        assertEquals(PlayEnding.SKIPPED, left.ending)
        assertEquals("Song 6", left.title)
        assertEquals("Artist", left.artist)
        store.clear()
        assertEquals(emptyList<PlayEvent>(), store.recentLocalSkips())
    }

    @Test fun delayedObservationsCannotPushNewerSkipsOutOfTheBoundedSnapshot() = runBlocking {
        val store = store()
        for (i in 1..200) store.save(play(i))
        store.save(play(0))
        store.save(play(201))
        store.summary()
        assertEquals((201 downTo 2).map { "song-$it" }, store.recentLocalSkips().map { it.songId })
    }
}
